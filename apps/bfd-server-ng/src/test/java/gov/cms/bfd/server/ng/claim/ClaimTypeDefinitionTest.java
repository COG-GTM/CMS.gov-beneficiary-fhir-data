package gov.cms.bfd.server.ng.claim;

import static org.junit.jupiter.api.Assertions.assertEquals;

import gov.cms.bfd.server.ng.claim.model.ClaimInstitutionalNch;
import gov.cms.bfd.server.ng.claim.model.ClaimInstitutionalSharedSystems;
import gov.cms.bfd.server.ng.claim.model.ClaimRx;
import gov.cms.bfd.server.ng.claim.model.SystemType;
import org.junit.jupiter.api.Test;

class ClaimTypeDefinitionTest {

  private static String normalize(String jpql) {
    return jpql.trim().replaceAll("\\s+", " ");
  }

  @Test
  void idQueryDropsOptionalLineFetch() {
    var definition =
        new ClaimTypeDefinition(
            """
            SELECT c
            FROM ClaimInstitutionalSharedSystems c
            JOIN FETCH c.beneficiary b
            LEFT JOIN FETCH c.claimItems AS cl
            """,
            ClaimInstitutionalSharedSystems.class,
            SystemType.SS);

    assertEquals(
        "SELECT DISTINCT c.claimUniqueId FROM ClaimInstitutionalSharedSystems c JOIN c.beneficiary b",
        normalize(definition.idQuery()));
  }

  @Test
  void idQueryKeepsRequiredLineJoin() {
    var definition =
        new ClaimTypeDefinition(
            """
            SELECT c
            FROM ClaimInstitutionalNch c
            JOIN FETCH c.beneficiary b
            JOIN FETCH c.claimItems AS cl
            """,
            ClaimInstitutionalNch.class,
            SystemType.NCH);

    assertEquals(
        "SELECT DISTINCT c.claimUniqueId FROM ClaimInstitutionalNch c JOIN c.beneficiary b"
            + " JOIN c.claimItems AS cl",
        normalize(definition.idQuery()));
  }

  @Test
  void idQueryForClaimWithoutLines() {
    var definition =
        new ClaimTypeDefinition(
            """
            SELECT c
            FROM ClaimRx c
            JOIN FETCH c.beneficiary b
            """,
            ClaimRx.class,
            SystemType.DDPS);

    assertEquals(
        "SELECT DISTINCT c.claimUniqueId FROM ClaimRx c JOIN c.beneficiary b",
        normalize(definition.idQuery()));
  }
}
