package fr.tropicube.fallenkingdoms.game;

import java.util.UUID;

/** One claimable crate with a deadline shared by every carrier and interception. */
final class ConvoyRound {
    private final int duration;
    private int deadline;
    private boolean pickedUp;
    private UUID carrier;
    private boolean delivered;

    ConvoyRound(int duration, int phaseEnd) {
        this.duration = duration;
        this.deadline = phaseEnd;
    }

    boolean active(int now) {
        return !delivered && now < deadline;
    }

    int remaining(int now) {
        return active(now) ? deadline - now : 0;
    }

    UUID carrier() {
        return carrier;
    }

    boolean claim(UUID player, int now) {
        if (carrier != null || !active(now)) return false;
        if (!pickedUp) {
            deadline = Math.min(now + duration, deadline);
            pickedUp = true;
        }
        carrier = player;
        return true;
    }

    boolean drop(UUID player, int now) {
        if (!player.equals(carrier) || !active(now)) return false;
        carrier = null;
        return true;
    }

    boolean deliver(UUID player, int now) {
        if (!player.equals(carrier) || !active(now)) return false;
        carrier = null;
        delivered = true;
        return true;
    }
}
