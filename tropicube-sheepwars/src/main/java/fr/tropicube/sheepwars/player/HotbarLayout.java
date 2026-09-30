package fr.tropicube.sheepwars.player;

import java.util.stream.IntStream;

/** Four distinct combat slots, stored as player preference across SheepWars instances. */
public record HotbarLayout(int swordSlot, int bowSlot, int arrowSlot, int sheepSlot) {
    public static final HotbarLayout DEFAULT = new HotbarLayout(0, 2, 1, 3);

    public HotbarLayout {
        int[] slots = {swordSlot, bowSlot, arrowSlot, sheepSlot};
        if (IntStream.of(slots).distinct().count() != 4
                || IntStream.of(slots).anyMatch(slot -> slot < 0 || slot > 8)) {
            throw new IllegalArgumentException("Les quatre emplacements doivent être distincts et compris entre 0 et 8");
        }
    }

    public enum Role { SWORD, BOW, ARROW, SHEEP }

    public int slot(Role role) {
        return switch (role) {
            case SWORD -> swordSlot;
            case BOW -> bowSlot;
            case ARROW -> arrowSlot;
            case SHEEP -> sheepSlot;
        };
    }

    /** Swaps occupied roles so every click always yields a valid layout. */
    public HotbarLayout with(Role role, int slot) {
        if (slot < 0 || slot > 8) throw new IllegalArgumentException("Emplacement hors barre : " + slot);
        int[] values = {swordSlot, bowSlot, arrowSlot, sheepSlot};
        int old = values[role.ordinal()];
        for (int index = 0; index < values.length; index++) {
            if (index != role.ordinal() && values[index] == slot) values[index] = old;
        }
        values[role.ordinal()] = slot;
        return new HotbarLayout(values[0], values[1], values[2], values[3]);
    }
}
