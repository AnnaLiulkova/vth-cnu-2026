package ua.cdu.edu.fotius.fspm.valorant.analytics.domain.model;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ua.cdu.edu.fotius.fspm.valorant.analytics.domain.exception.DomainException;

import static org.junit.jupiter.api.Assertions.*;

class MatchTest {

    @Test
    @DisplayName("GIVEN valid data WHEN recording player performance THEN creates Match aggregate with MatchPlayer")
    void shouldCreateValidMatchAggregateWithPlayerPerformance() {
        Match match = Match.create(MatchId.generate(), new RosterId("r-101"), "Ascent", true, 5);
        PlayerStats stats = new PlayerStats(22, 12, 5, 310, false);
        RatingOutcome rating = new RatingOutcome(24, "ASCENDANT_2");

        match.recordPlayerPerformance(new PlayerId("p-001"), stats, rating);

        assertEquals("r-101", match.getRosterId().value());
        assertEquals("Ascent", match.getMapName());
        assertEquals(MatchResult.WIN, match.getResult());
        assertEquals(1, match.getPlayers().size());
        assertNotNull(match.getPlayers().getFirst().getId());
        assertEquals(24, match.getPlayers().getFirst().getRatingOutcome().deltaRR());
    }

    @Test
    @DisplayName("GIVEN duplicate player WHEN recordPlayerPerformance THEN throws DUPLICATE_PLAYER")
    void shouldRejectDuplicatePlayerInMatch() {
        Match match = Match.create(MatchId.generate(), new RosterId("r-101"), "Ascent", false, -4);
        PlayerStats stats = new PlayerStats(15, 10, 4, 250, false);
        RatingOutcome rating = new RatingOutcome(-15, "DEMOTED");

        match.recordPlayerPerformance(new PlayerId("p-001"), stats, rating);

        DomainException ex = assertThrows(DomainException.class, () ->
                match.recordPlayerPerformance(new PlayerId("p-001"), stats, rating)
        );
        assertEquals("DUPLICATE_PLAYER", ex.getCode());
    }

    @Test
    @DisplayName("GIVEN negative kills/deaths/assists WHEN creating PlayerStats THEN throws INVALID_STATS")
    void shouldRejectNegativeKda() {
        DomainException ex = assertThrows(DomainException.class, () ->
                new PlayerStats(-1, 10, 2, 200, false)
        );
        assertEquals("INVALID_STATS", ex.getCode());
    }

    @Test
    @DisplayName("GIVEN negative combatScore WHEN creating PlayerStats THEN throws INVALID_COMBAT_SCORE")
    void shouldRejectNegativeCombatScore() {
        DomainException ex = assertThrows(DomainException.class, () ->
                new PlayerStats(10, 10, 2, -50, false)
        );
        assertEquals("INVALID_COMBAT_SCORE", ex.getCode());
    }

    @Test
    @DisplayName("GIVEN blank identifiers or mapName THEN throws respective DomainException")
    void shouldRejectBlankValueObjectsAndMapName() {
        assertEquals("INVALID_MATCH_ID", assertThrows(DomainException.class, () -> new MatchId(" ")).getCode());
        assertEquals("INVALID_ROSTER_ID", assertThrows(DomainException.class, () -> new RosterId("")).getCode());
        assertEquals("INVALID_PLAYER_ID", assertThrows(DomainException.class, () -> new PlayerId(null)).getCode());
        assertEquals("INVALID_TIER_STATUS", assertThrows(DomainException.class, () -> new RatingOutcome(10, " ")).getCode());
        assertEquals("INVALID_MAP_NAME", assertThrows(DomainException.class, () ->
                Match.create(MatchId.generate(), new RosterId("r-101"), "  ", true, 2)
        ).getCode());
    }
}