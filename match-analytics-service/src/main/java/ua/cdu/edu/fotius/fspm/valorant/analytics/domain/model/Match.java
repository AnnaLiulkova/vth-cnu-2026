package ua.cdu.edu.fotius.fspm.valorant.analytics.domain.model;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import ua.cdu.edu.fotius.fspm.valorant.analytics.domain.exception.DomainException;

public class Match {
    private final MatchId id;
    private final RosterId rosterId;
    private final String mapName;
    private final MatchResult result;
    private final int roundMargin;
    private final List<MatchPlayer> players;

    public Match(MatchId id,
                 RosterId rosterId,
                 String mapName,
                 MatchResult result,
                 int roundMargin,
                 List<MatchPlayer> players) {
        if (mapName == null || mapName.isBlank()) {
            throw new DomainException("INVALID_MAP_NAME", "Map name is required");
        }
        this.id = Objects.requireNonNull(id);
        this.rosterId = Objects.requireNonNull(rosterId);
        this.mapName = mapName.trim();
        this.result = Objects.requireNonNull(result);
        this.roundMargin = roundMargin;
        this.players = new ArrayList<>(players != null ? players : List.of());
    }

    public static Match create(MatchId id, RosterId rosterId, String mapName, boolean isWin, int roundMargin) {
        return new Match(id, rosterId, mapName, MatchResult.fromWin(isWin), roundMargin, new ArrayList<>());
    }

    public void recordPlayerPerformance(PlayerId playerId, PlayerStats stats, RatingOutcome ratingOutcome) {
        if (players.stream().anyMatch(p -> p.getPlayerId().equals(playerId))) {
            throw new DomainException("DUPLICATE_PLAYER", "Player " + playerId.value() + " is already recorded in this match");
        }
        players.add(new MatchPlayer(UUID.randomUUID().toString(), playerId, stats, ratingOutcome));
    }

    public MatchId getId() { return id; }
    public RosterId getRosterId() { return rosterId; }
    public String getMapName() { return mapName; }
    public MatchResult getResult() { return result; }
    public int getRoundMargin() { return roundMargin; }
    public List<MatchPlayer> getPlayers() { return List.copyOf(players); }
}
