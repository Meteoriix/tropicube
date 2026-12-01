package fr.tropicube.docker.model;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Immutable Lobby-to-Velocity request, stored as one Redis value until acknowledged. */
public record MatchmakingRequest(UUID playerId, String templateId, double rating, long queuedAt,
                                 List<UUID> members) {
    public static final int QUEUE_TTL_SECONDS = 1800;
    public static final int REQUEST_TTL_SECONDS = 10;
    public static final String REQUEST_PREFIX = "matchmaking:request:";
    public static final String REPLY_PREFIX = "matchmaking:reply:";

    public MatchmakingRequest {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(templateId, "templateId");
        members = List.copyOf(members);
        if (!Double.isFinite(rating) || queuedAt <= 0 || !members.contains(playerId)
                || members.stream().distinct().count() != members.size()) {
            throw new IllegalArgumentException("Invalid matchmaking request");
        }
    }

    /** Returns the leader and the party members who selected automatic following. */
    public static List<UUID> followingMembers(PartySnapshot party, UUID playerId) {
        if (party == null) return List.of(playerId);
        return party.members().stream()
                .filter(member -> member.playerId().equals(playerId) || member.followEnabled())
                .map(PartyMember::playerId).toList();
    }
}
