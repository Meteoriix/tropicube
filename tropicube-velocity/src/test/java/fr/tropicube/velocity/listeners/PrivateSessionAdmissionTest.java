package fr.tropicube.velocity.listeners;

import fr.tropicube.docker.model.InstanceMode;
import fr.tropicube.docker.model.ServerInstance;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PrivateSessionAdmissionTest {
    @Test
    void trainingOnlyAdmitsItsOwnerWithoutAdministrativePermission() {
        UUID owner = UUID.randomUUID();
        ServerInstance instance = new ServerInstance("instance", "sheepwars", "training", 25566, true);
        instance.setMode(InstanceMode.TEST);
        instance.setTraining(true);
        instance.setServerType("SHEEPWARS");
        instance.setMaxPlayers(1);
        instance.setStatus(ServerInstance.Status.GAME_WAITING);
        instance.addWhitelistedPlayer(owner);
        instance = ServerInstance.fromJson(instance.toJson());

        assertTrue(PlayerConnectionListener.privateSessionAllowed(instance, owner, false, false, true));
        assertFalse(PlayerConnectionListener.privateSessionAllowed(instance, UUID.randomUUID(), true, true, true));
        assertFalse(PlayerConnectionListener.privateSessionAllowed(instance, owner, true, true, false));
        instance.setStatus(ServerInstance.Status.GAME_ENDING);
        assertFalse(PlayerConnectionListener.privateSessionAllowed(instance, owner, true, true, true));
    }

    @Test
    void existingAdministrativeTestsStillRequireTheAdminToggleAndPermission() {
        UUID owner = UUID.randomUUID();
        ServerInstance instance = new ServerInstance("instance", "sheepwars", "admin-test", 25566, true);
        instance.setMode(InstanceMode.TEST);
        instance.setStatus(ServerInstance.Status.GAME_PLAYING);
        instance.addWhitelistedPlayer(owner);

        assertFalse(PlayerConnectionListener.privateSessionAllowed(instance, owner, false, true, true));
        assertFalse(PlayerConnectionListener.privateSessionAllowed(instance, owner, true, false, true));
        assertTrue(PlayerConnectionListener.privateSessionAllowed(instance, owner, true, true, false));
    }
}
