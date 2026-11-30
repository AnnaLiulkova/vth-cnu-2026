package ua.cdu.edu.fotius.fspm.valorant.analytics.domain.model;

import ua.cdu.edu.fotius.fspm.valorant.analytics.domain.exception.DomainException;

public record PlayerStats(int kills, int deaths, int assists, int combatScore, boolean isAfk) {
    public PlayerStats {
        if (kills < 0 || deaths < 0 || assists < 0) {
            throw new DomainException("INVALID_STATS", "Kills, deaths and assists cannot be negative");
        }
        if (combatScore < 0) {
            throw new DomainException("INVALID_COMBAT_SCORE", "Combat score cannot be negative");
        }
    }
}