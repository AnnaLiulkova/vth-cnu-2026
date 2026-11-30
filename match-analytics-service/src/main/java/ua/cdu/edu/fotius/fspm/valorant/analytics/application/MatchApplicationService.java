package ua.cdu.edu.fotius.fspm.valorant.analytics.application;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.micronaut.http.client.exceptions.HttpClientResponseException;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import ua.cdu.edu.fotius.fspm.valorant.analytics.domain.exception.DomainException;
import ua.cdu.edu.fotius.fspm.valorant.analytics.domain.model.Match;
import ua.cdu.edu.fotius.fspm.valorant.analytics.domain.model.MatchHistoryEntry;
import ua.cdu.edu.fotius.fspm.valorant.analytics.domain.model.MatchId;
import ua.cdu.edu.fotius.fspm.valorant.analytics.domain.model.PlayerId;
import ua.cdu.edu.fotius.fspm.valorant.analytics.domain.model.PlayerStats;
import ua.cdu.edu.fotius.fspm.valorant.analytics.domain.model.RatingOutcome;
import ua.cdu.edu.fotius.fspm.valorant.analytics.domain.model.RosterId;
import ua.cdu.edu.fotius.fspm.valorant.analytics.domain.repository.MatchRepository;
import ua.cdu.edu.fotius.fspm.valorant.analytics.infrastructure.client.RankCalculatorClient;
import ua.cdu.edu.fotius.fspm.valorant.analytics.infrastructure.client.RosterServiceClient;

@Singleton
public class MatchApplicationService {

    private static final Logger log = LoggerFactory.getLogger(MatchApplicationService.class);

    private final MatchRepository matchRepository;
    private final RankCalculatorClient rankClient;
    private final RosterServiceClient rosterClient;

    @Inject
    public MatchApplicationService(MatchRepository matchRepository,
                                   RankCalculatorClient rankClient,
                                   RosterServiceClient rosterClient) {
        this.matchRepository = matchRepository;
        this.rankClient = rankClient;
        this.rosterClient = rosterClient;
    }

    public Match submitMatch(RosterId rosterId,
                             PlayerId playerId,
                             String mapName,
                             boolean isWin,
                             int roundMargin,
                             PlayerStats stats,
                             String bearerToken) {
        // 1. Validate match invariants early (before external HTTP calls)
        Match match = Match.create(MatchId.generate(), rosterId, mapName, isWin, roundMargin);

        // 2. Check roster status (fail-fast)
        verifyRosterIsLocked(rosterId, bearerToken);

        // 3. Calculate rating
        var rankRes = rankClient.calculateRating(new RankCalculatorClient.RankCalculationRequest(
                isWin, roundMargin, stats.kills(), stats.deaths(), stats.assists(), stats.combatScore(), stats.isAfk()
        ));
        RatingOutcome rating = new RatingOutcome(rankRes.deltaRR(), rankRes.tierStatus());
        log.info("Rank calculated for roster {}: deltaRR={}, tierStatus={}",
                rosterId.value(), rating.deltaRR(), rating.tierStatus());

        match.recordPlayerPerformance(playerId, stats, rating);

        // 4. Archive roster FIRST (outside DB transaction)
        archiveRoster(rosterId, bearerToken);

        // 5. Persist match aggregate; compensate on failure
        try {
            matchRepository.save(match);
        } catch (Exception e) {
            compensateUnarchive(rosterId, bearerToken);
            throw new DomainException("MATCH_PERSISTENCE_FAILED", "Failed to persist match: " + e.getMessage());
        }

        log.info("Match recorded: matchId={}", match.getId().value());
        return match;
    }

    public List<MatchHistoryEntry> getMatchHistory(PlayerId playerId) {
        return matchRepository.findHistoryByPlayerId(playerId);
    }

    private void verifyRosterIsLocked(RosterId rosterId, String token) {
        try {
            var roster = rosterClient.getRoster(rosterId.value(), token);
            if ("ARCHIVED".equals(roster.status())) {
                log.warn("Roster {} is ARCHIVED (already submitted), rejecting", rosterId.value());
                throw new DomainException("MATCH_ALREADY_SUBMITTED",
                        "Match already submitted for roster " + rosterId.value());
            }
            if (!"LOCKED".equals(roster.status())) {
                log.warn("Roster {} is {} (not LOCKED), rejecting", rosterId.value(), roster.status());
                throw new DomainException("ROSTER_NOT_LOCKED",
                        "Roster must be LOCKED before match submission (current status: " + roster.status() + ")");
            }
        } catch (DomainException e) {
            throw e;
        } catch (HttpClientResponseException e) {
            if (e.getStatus().getCode() == 404) {
                throw new DomainException("ROSTER_NOT_FOUND", "Roster not found for roster " + rosterId.value());
            }
            throw new DomainException("ROSTER_VERIFICATION_FAILED",
                    "Could not verify roster status for roster " + rosterId.value() + ": " + e.getMessage());
        } catch (Exception e) {
            throw new DomainException("ROSTER_VERIFICATION_FAILED",
                    "Could not verify roster status for roster " + rosterId.value() + ": " + e.getMessage());
        }
    }

    private void archiveRoster(RosterId rosterId, String token) {
        try {
            rosterClient.archiveRoster(rosterId.value(), token);
            log.info("Roster {} archived", rosterId.value());
        } catch (HttpClientResponseException e) {
            if (e.getStatus().getCode() == 409) {
                log.warn("Roster {} already archived (409)", rosterId.value());
                throw new DomainException("MATCH_ALREADY_SUBMITTED",
                        "Match already submitted for roster " + rosterId.value());
            }
            log.warn("Failed to archive roster {}: {}", rosterId.value(), e.getMessage());
            throw new DomainException("ROSTER_ARCHIVE_FAILED",
                    "Failed to archive roster " + rosterId.value() + ": " + e.getMessage());
        } catch (Exception e) {
            log.warn("Failed to archive roster {}: {}", rosterId.value(), e.getMessage());
            throw new DomainException("ROSTER_ARCHIVE_FAILED",
                    "Failed to archive roster " + rosterId.value() + ": " + e.getMessage());
        }
    }

    private void compensateUnarchive(RosterId rosterId, String token) {
        try {
            rosterClient.unarchiveRoster(rosterId.value(), token);
            log.info("Compensated: roster {} unarchived", rosterId.value());
        } catch (Exception ignored) {
            log.warn("Compensation failed for roster {}: {}", rosterId.value(), ignored.getMessage());
        }
    }
}
