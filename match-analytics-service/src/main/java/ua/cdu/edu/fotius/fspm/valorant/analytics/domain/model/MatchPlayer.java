package ua.cdu.edu.fotius.fspm.valorant.analytics.domain.model;

import java.util.Objects;

public class MatchPlayer {
    private final String id;
    private final PlayerId playerId;
    private final PlayerStats stats;
    private final RatingOutcome ratingOutcome;

    public MatchPlayer(String id, PlayerId playerId, PlayerStats stats, RatingOutcome ratingOutcome) {
        this.id = Objects.requireNonNull(id, "MatchPlayer id cannot be null");
        this.playerId = Objects.requireNonNull(playerId, "PlayerId cannot be null");
        this.stats = Objects.requireNonNull(stats, "PlayerStats cannot be null");
        this.ratingOutcome = Objects.requireNonNull(ratingOutcome, "RatingOutcome cannot be null");
    }

    public String getId() { return id; }
    public PlayerId getPlayerId() { return playerId; }
    public PlayerStats getStats() { return stats; }
    public RatingOutcome getRatingOutcome() { return ratingOutcome; }
}