package gov.cms.bfd.server.ng.claim;

import gov.cms.bfd.server.ng.DbFilterBuilder;
import gov.cms.bfd.server.ng.claim.filter.*;
import gov.cms.bfd.server.ng.claim.model.*;
import gov.cms.bfd.server.ng.input.ClaimSearchCriteria;
import gov.cms.bfd.server.ng.input.DateTimeRange;
import gov.cms.bfd.server.ng.util.LogUtil;
import io.micrometer.core.annotation.Timed;
import io.micrometer.core.aop.MeterTag;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;
import lombok.AllArgsConstructor;
import org.springframework.stereotype.Repository;

/** Repository methods for claims. */
@Repository
@AllArgsConstructor
public class ClaimRepository {

  private final ClaimAsyncService asyncService;

  private static final int MAX_CLAIM_BATCH = 10_000;

  private static final String CLAIM_PROFESSIONAL_SHARED_SYSTEMS =
      """
              SELECT c
              FROM ClaimProfessionalSharedSystems c
              JOIN FETCH c.beneficiary b
              LEFT JOIN FETCH c.claimItems AS cl
            """;

  private static final String CLAIM_PROFESSIONAL_NCH =
      """
              SELECT c
              FROM ClaimProfessionalNch c
              JOIN FETCH c.beneficiary b
              JOIN FETCH c.claimItems AS cl
            """;

  private static final String CLAIM_INSTITUTIONAL_SHARED_SYSTEMS =
      """
              SELECT c
              FROM ClaimInstitutionalSharedSystems c
              JOIN FETCH c.beneficiary b
              LEFT JOIN FETCH c.claimItems AS cl
            """;

  private static final String CLAIM_INSTITUTIONAL_NCH =
      """
              SELECT c
              FROM ClaimInstitutionalNch c
              JOIN FETCH c.beneficiary b
              JOIN FETCH c.claimItems AS cl
            """;

  private static final String CLAIM_RX =
      """
              SELECT c
              FROM ClaimRx c
              JOIN FETCH c.beneficiary b
            """;

  private static final List<ClaimTypeDefinition> ALL_CLAIM_TYPES =
      List.of(
          new ClaimTypeDefinition(
              CLAIM_PROFESSIONAL_SHARED_SYSTEMS,
              ClaimProfessionalSharedSystems.class,
              SystemType.SS),
          new ClaimTypeDefinition(
              CLAIM_PROFESSIONAL_NCH, ClaimProfessionalNch.class, SystemType.NCH),
          new ClaimTypeDefinition(
              CLAIM_INSTITUTIONAL_SHARED_SYSTEMS,
              ClaimInstitutionalSharedSystems.class,
              SystemType.SS),
          new ClaimTypeDefinition(
              CLAIM_INSTITUTIONAL_NCH, ClaimInstitutionalNch.class, SystemType.NCH),
          new ClaimTypeDefinition(CLAIM_RX, ClaimRx.class, SystemType.DDPS));

  /**
   * Search for a claim by its ID.
   *
   * @param claimUniqueId claim ID
   * @param claimThroughDate claim through date
   * @param lastUpdated last updated
   * @return claim
   */
  @Timed(value = "application.claim.search_by_id")
  public Optional<ClaimBase> findById(
      long claimUniqueId,
      @MeterTag(
              key = "hasClaimThroughDate",
              expression = "lowerBound.isPresent() || upperBound.isPresent()")
          DateTimeRange claimThroughDate,
      @MeterTag(
              key = "hasLastUpdated",
              expression = "lowerBound.isPresent() || upperBound.isPresent()")
          DateTimeRange lastUpdated) {
    var paramBuilders =
        List.of(
            new BillablePeriodFilterParam(claimThroughDate),
            new LastUpdatedFilterParam(lastUpdated));

    var professionalSharedSystemsClaims =
        asyncService.findByIdInClaimType(
            CLAIM_PROFESSIONAL_SHARED_SYSTEMS,
            ClaimProfessionalSharedSystems.class,
            ClaimProfessionalSharedSystems.getSystemType(),
            claimUniqueId,
            paramBuilders);

    var professionalNchClaims =
        asyncService.findByIdInClaimType(
            CLAIM_PROFESSIONAL_NCH,
            ClaimProfessionalNch.class,
            ClaimProfessionalSharedSystems.getSystemType(),
            claimUniqueId,
            paramBuilders);

    var institutionalSharedSystemsClaims =
        asyncService.findByIdInClaimType(
            CLAIM_INSTITUTIONAL_SHARED_SYSTEMS,
            ClaimInstitutionalSharedSystems.class,
            ClaimInstitutionalSharedSystems.getSystemType(),
            claimUniqueId,
            paramBuilders);

    var institutionalNchClaims =
        asyncService.findByIdInClaimType(
            CLAIM_INSTITUTIONAL_NCH,
            ClaimInstitutionalNch.class,
            ClaimInstitutionalNch.getSystemType(),
            claimUniqueId,
            paramBuilders);

    var rxClaims =
        asyncService.findByIdInClaimType(
            CLAIM_RX, ClaimRx.class, ClaimRx.getSystemType(), claimUniqueId, paramBuilders);

    // Wait for all queries
    CompletableFuture.allOf(
            professionalNchClaims,
            professionalSharedSystemsClaims,
            institutionalSharedSystemsClaims,
            institutionalNchClaims,
            rxClaims)
        .join();

    var allClaims = new ArrayList<ClaimBase>();
    professionalNchClaims.join().ifPresent(allClaims::add);
    professionalSharedSystemsClaims.join().ifPresent(allClaims::add);
    institutionalSharedSystemsClaims.join().ifPresent(allClaims::add);
    institutionalNchClaims.join().ifPresent(allClaims::add);
    rxClaims.join().ifPresent(allClaims::add);

    var result = allClaims.stream().findFirst();

    result.ifPresent(claim -> LogUtil.logBeneSk(claim.getBeneficiary().getBeneSk()));

    return result;
  }

  /**
   * Returns one page of the given beneficiary's claims that pass {@code claimFilter}, ordered by
   * claim ID. Only claim IDs are read for the whole beneficiary; full claims are loaded in batches
   * in ID order until the page is filled.
   *
   * @param criteria filter criteria, including the page offset and limit
   * @param claimFilter claims to keep, applied before the offset and limit
   * @return claims
   */
  @Timed(value = "application.claim.search_by_bene")
  public List<ClaimBase> findByBeneXrefSk(
      @MeterTag(key = "hasClaimThroughDate", expression = "hasClaimThroughDate()")
          @MeterTag(key = "hasLastUpdated", expression = "hasLasUpdated()")
          @MeterTag(key = "hasTags", expression = "hasTags()")
          @MeterTag(key = "hasClaimTypeCodes", expression = "hasClaimTypeCodes()")
          @MeterTag(key = "hasSources", expression = "hasSources()")
          ClaimSearchCriteria criteria,
      Predicate<ClaimBase> claimFilter) {

    List<DbFilterBuilder> filterBuilders =
        List.of(
            new BillablePeriodFilterParam(criteria.claimThroughDate()),
            new LastUpdatedFilterParam(criteria.lastUpdated()),
            new ClaimTypeCodeFilterParam(criteria.claimTypeCodes()),
            new TagCriteriaFilterParam(criteria.tagCriteria()),
            new SourceFilterParam(criteria.sources()));

    var claimTypes =
        ALL_CLAIM_TYPES.stream()
            .filter(claimTypeDefinition -> claimTypeDefinition.matchesSystemType(filterBuilders))
            .toList();
    var idFutures =
        claimTypes.stream()
            .map(
                d ->
                    asyncService.fetchClaimIds(
                        d.idQuery(), d.systemType(), criteria, filterBuilders))
            .toList();
    CompletableFuture.allOf(idFutures.toArray(new CompletableFuture[0])).join();

    // Same order as sorting the concatenated per-type results by claim ID (a stable sort).
    var keys = new ArrayList<ClaimKey>();
    for (var typeIndex = 0; typeIndex < claimTypes.size(); typeIndex++) {
      for (var claimUniqueId : idFutures.get(typeIndex).join()) {
        keys.add(new ClaimKey(typeIndex, claimUniqueId));
      }
    }
    keys.sort(
        Comparator.comparingLong(ClaimKey::claimUniqueId)
            .thenComparingInt(ClaimKey::claimTypeIndex));

    // Like the old lazy skip/limit stream, an empty or invalid page tests no claims.
    long wanted =
        criteria.resolveOffset() < 0 || criteria.resolveLimit() <= 0
            ? 0
            : (long) criteria.resolveOffset() + criteria.resolveLimit();
    var matches = new ArrayList<ClaimBase>();
    var next = 0;
    var batchSize = 0L;
    while (matches.size() < wanted && next < keys.size()) {
      batchSize = Math.min(MAX_CLAIM_BATCH, Math.max(wanted - matches.size(), batchSize * 2));
      var batch = keys.subList(next, (int) Math.min(keys.size(), next + batchSize));
      next += batch.size();
      for (var claim : fetchClaimBatch(claimTypes, batch, criteria, filterBuilders)) {
        if (matches.size() < wanted && claimFilter.test(claim)) {
          matches.add(claim);
        }
      }
    }
    return matches.stream().skip(criteria.resolveOffset()).limit(criteria.resolveLimit()).toList();
  }

  private List<ClaimBase> fetchClaimBatch(
      List<ClaimTypeDefinition> claimTypes,
      List<ClaimKey> batch,
      ClaimSearchCriteria criteria,
      List<DbFilterBuilder> filterBuilders) {
    var futures = new ArrayList<CompletableFuture<? extends List<? extends ClaimBase>>>();
    for (var typeIndex = 0; typeIndex < claimTypes.size(); typeIndex++) {
      var index = typeIndex;
      var ids =
          batch.stream()
              .filter(k -> k.claimTypeIndex() == index)
              .map(ClaimKey::claimUniqueId)
              .toList();
      var d = claimTypes.get(typeIndex);
      futures.add(
          ids.isEmpty()
              ? CompletableFuture.completedFuture(List.of())
              : asyncService.fetchClaims(
                  d.baseQuery(), d.claimClass(), d.systemType(), criteria, filterBuilders, ids));
    }
    CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).join();

    var claimsByKey = new HashMap<ClaimKey, ClaimBase>();
    for (var typeIndex = 0; typeIndex < claimTypes.size(); typeIndex++) {
      for (var claim : futures.get(typeIndex).join()) {
        claimsByKey.put(new ClaimKey(typeIndex, claim.getClaimUniqueId()), claim);
      }
    }
    return batch.stream().map(claimsByKey::get).filter(Objects::nonNull).toList();
  }

  private record ClaimKey(int claimTypeIndex, long claimUniqueId) {}
}
