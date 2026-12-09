package fr.tropicube.docker.model;

/** Transient stage published by Velocity in addition to the existing queue reservation. */
public record MatchmakingStatus(String templateId, Phase phase) {
    public static final String KEY_PREFIX = "matchmaking:phase:";

    public enum Phase {
        QUEUED, PREPARING, TRANSFERRING
    }

    /** A transfer can briefly outlive its queue reservation. */
    public static MatchmakingStatus read(String queuedTemplate, String stage) {
        if (stage != null) {
            String[] parts = stage.split(":", 3);
            if (parts.length == 3 && !parts[0].isBlank()) {
                if ("TRANSFERRING".equals(parts[1]) && (queuedTemplate == null || queuedTemplate.equals(parts[0])))
                    return new MatchmakingStatus(parts[0], Phase.TRANSFERRING);
                if ("PREPARING".equals(parts[1]) && parts[0].equals(queuedTemplate))
                    return new MatchmakingStatus(parts[0], Phase.PREPARING);
            }
        }
        return queuedTemplate == null ? null : new MatchmakingStatus(queuedTemplate, Phase.QUEUED);
    }
}
