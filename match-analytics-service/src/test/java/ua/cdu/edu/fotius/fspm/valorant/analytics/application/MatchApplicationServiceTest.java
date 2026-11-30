package ua.cdu.edu.fotius.fspm.valorant.analytics.application;

import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import ua.cdu.edu.fotius.fspm.valorant.analytics.domain.exception.DomainException;
import ua.cdu.edu.fotius.fspm.valorant.analytics.domain.model.Match;
import ua.cdu.edu.fotius.fspm.valorant.analytics.domain.model.MatchHistoryEntry;
import ua.cdu.edu.fotius.fspm.valorant.analytics.domain.model.MatchResult;
import ua.cdu.edu.fotius.fspm.valorant.analytics.domain.model.PlayerId;
import ua.cdu.edu.fotius.fspm.valorant.analytics.domain.model.PlayerStats;
import ua.cdu.edu.fotius.fspm.valorant.analytics.domain.model.RosterId;
import ua.cdu.edu.fotius.fspm.valorant.analytics.domain.repository.MatchRepository;
import ua.cdu.edu.fotius.fspm.valorant.analytics.infrastructure.client.RankCalculatorClient;
import ua.cdu.edu.fotius.fspm.valorant.analytics.infrastructure.client.RosterServiceClient;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class MatchApplicationServiceTest {

    private static final String TOKEN = "Bearer jwt-token-for-ProGamer#EUW";

    private MatchRepository matchRepository;
    private RankCalculatorClient rankClient;
    private RosterServiceClient rosterClient;
    private MatchApplicationService service;

    @BeforeEach
    void setUp() {
        matchRepository = mock(MatchRepository.class);
        rankClient = mock(RankCalculatorClient.class);
        rosterClient = mock(RosterServiceClient.class);
        service = new MatchApplicationService(matchRepository, rankClient, rosterClient);
    }

    @Test
    @DisplayName("GIVEN LOCKED roster WHEN submitMatch THEN executes orchestration in order and saves aggregate")
    void submitMatchHappyPath() {
        when(rosterClient.getRoster("r-101", TOKEN))
                .thenReturn(new RosterServiceClient.RosterResponse("r-101", "p-001", "Ascent", "LOCKED", null, null));
        when(rankClient.calculateRating(any()))
                .thenReturn(new RankCalculatorClient.RankCalculationResponse(24, "PROMOTED"));

        PlayerStats stats = new PlayerStats(22, 12, 5, 310, false);
        Match match = service.submitMatch(new RosterId("r-101"), new PlayerId("p-001"), "Ascent", true, 5, stats, TOKEN);

        assertEquals(MatchResult.WIN, match.getResult());
        assertEquals(1, match.getPlayers().size());
        assertEquals(24, match.getPlayers().getFirst().getRatingOutcome().deltaRR());

        InOrder inOrder = inOrder(rosterClient, rankClient, matchRepository);
        inOrder.verify(rosterClient).getRoster("r-101", TOKEN);
        inOrder.verify(rankClient).calculateRating(any());
        inOrder.verify(rosterClient).archiveRoster("r-101", TOKEN);
        inOrder.verify(matchRepository).save(match);
        verify(rosterClient, never()).unarchiveRoster(any(), any());
    }

    @Test
    @DisplayName("GIVEN DB save fails after archive WHEN submitMatch THEN compensates via unarchiveRoster and throws MATCH_PERSISTENCE_FAILED")
    void submitMatchCompensatesOnPersistenceFailure() {
        when(rosterClient.getRoster("r-101", TOKEN))
                .thenReturn(new RosterServiceClient.RosterResponse("r-101", "p-001", "Ascent", "LOCKED", null, null));
        when(rankClient.calculateRating(any()))
                .thenReturn(new RankCalculatorClient.RankCalculationResponse(20, "MAINTAINED"));
        doThrow(new RuntimeException("DB connection lost")).when(matchRepository).save(any(Match.class));

        PlayerStats stats = new PlayerStats(18, 10, 4, 260, false);
        DomainException ex = assertThrows(DomainException.class, () ->
                service.submitMatch(new RosterId("r-101"), new PlayerId("p-001"), "Ascent", true, 4, stats, TOKEN)
        );

        assertEquals("MATCH_PERSISTENCE_FAILED", ex.getCode());
        verify(rosterClient).archiveRoster("r-101", TOKEN);
        verify(rosterClient).unarchiveRoster("r-101", TOKEN);
    }

    @Test
    @DisplayName("GIVEN DRAFT roster WHEN submitMatch THEN fails fast without calling RankCalculator or Repository")
    void submitMatchRejectsDraftRosterFailFast() {
        when(rosterClient.getRoster("r-101", TOKEN))
                .thenReturn(new RosterServiceClient.RosterResponse("r-101", "p-001", "Ascent", "DRAFT", null, null));

        PlayerStats stats = new PlayerStats(10, 10, 2, 180, false);
        DomainException ex = assertThrows(DomainException.class, () ->
                service.submitMatch(new RosterId("r-101"), new PlayerId("p-001"), "Ascent", true, 2, stats, TOKEN)
        );

        assertEquals("ROSTER_NOT_LOCKED", ex.getCode());
        verifyNoInteractions(rankClient, matchRepository);
        verify(rosterClient, never()).archiveRoster(any(), any());
    }

    @Test
    @DisplayName("GIVEN archive returns 409 WHEN submitMatch THEN throws MATCH_ALREADY_SUBMITTED and does not save")
    void submitMatchArchiveConflictDoesNotSave() {
        when(rosterClient.getRoster("r-101", TOKEN))
                .thenReturn(new RosterServiceClient.RosterResponse("r-101", "p-001", "Ascent", "LOCKED", null, null));
        when(rankClient.calculateRating(any()))
                .thenReturn(new RankCalculatorClient.RankCalculationResponse(15, "MAINTAINED"));
        doThrow(new HttpClientResponseException("Conflict", HttpResponse.status(HttpStatus.CONFLICT)))
                .when(rosterClient).archiveRoster("r-101", TOKEN);

        PlayerStats stats = new PlayerStats(15, 11, 3, 210, false);
        DomainException ex = assertThrows(DomainException.class, () ->
                service.submitMatch(new RosterId("r-101"), new PlayerId("p-001"), "Ascent", true, 3, stats, TOKEN)
        );

        assertEquals("MATCH_ALREADY_SUBMITTED", ex.getCode());
        verifyNoInteractions(matchRepository);
        verify(rosterClient, never()).unarchiveRoster(any(), any());
    }

    @Test
    @DisplayName("GIVEN playerId WHEN getMatchHistory THEN delegates to MatchRepository")
    void getMatchHistoryDelegatesToRepository() {
        PlayerId playerId = new PlayerId("p-001");
        List<MatchHistoryEntry> expected = List.of(
                new MatchHistoryEntry("m-1", "Ascent", "WIN", 20, "MAINTAINED")
        );
        when(matchRepository.findHistoryByPlayerId(playerId)).thenReturn(expected);

        List<MatchHistoryEntry> actual = service.getMatchHistory(playerId);

        assertEquals(expected, actual);
        verify(matchRepository).findHistoryByPlayerId(playerId);
    }
}