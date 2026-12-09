package fr.tropicube.velocity.commands;

import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.ProxyServer;
import fr.tropicube.velocity.managers.ConnectionRateLimiter;
import fr.tropicube.velocity.managers.MaintenanceManager;
import fr.tropicube.velocity.managers.TropiServerManager;
import fr.tropicube.velocity.managers.VelocityLanguageManager;
import fr.tropicube.velocity.util.MessageStyle;

/** Read-only operational summary for staff. */
public final class NetworkDiagnosticCommand implements SimpleCommand {
    private final ProxyServer proxy;
    private final TropiServerManager servers;
    private final VelocityLanguageManager language;
    private final MaintenanceManager maintenance;
    private final ConnectionRateLimiter limiter;

    public NetworkDiagnosticCommand(ProxyServer proxy, TropiServerManager servers, VelocityLanguageManager language,
                                    MaintenanceManager maintenance, ConnectionRateLimiter limiter) {
        this.proxy = proxy;
        this.servers = servers;
        this.language = language;
        this.maintenance = maintenance;
        this.limiter = limiter;
    }

    @Override public void execute(Invocation invocation) {
        servers.probeRedis().whenComplete((millis, failure) -> write(invocation, millis, failure));
    }

    private void write(Invocation invocation, Long redisMillis, Throwable failure) {
        boolean redisReady = failure == null;
        long onlineInstances = servers.getActiveInstances().values().stream().filter(instance -> instance.isOnline()).count();
        invocation.source().sendMessage(MessageStyle.component("<tc><aqua>Diagnostic réseau</aqua>\n"
                + "<gray>Joueurs:</gray> <white>" + proxy.getPlayerCount() + "</white>\n"
                + "<gray>Instances:</gray> <white>" + onlineInstances + "/" + servers.getActiveInstances().size() + "</white>\n"
                + "<gray>Redis:</gray> " + (redisReady ? "<green>OK</green> <dark_gray>(" + redisMillis + " ms)</dark_gray>" : "<red>ERREUR</red>") + "\n"
                + "<gray>Maintenance réseau:</gray> " + (maintenance.blocksNetwork() ? "<yellow>ACTIVE" : "<green>NON") + "\n"
                + "<gray>Adresses en quarantaine:</gray> <white>" + limiter.quarantinedAddresses()));
        for (var template : servers.templateDiagnostics()) {
            invocation.source().sendMessage(language.getComponent(invocation.source(), "proxy.diagnostic-template",
                    template.template(), template.creating(), template.waitingForPaper(), template.ready(),
                    template.creationFailures(), template.lastMillis(), template.averageMillis(),
                    template.transferring(), template.transfers(), template.transferFailures()));
        }
    }

    @Override public boolean hasPermission(Invocation invocation) {
        return invocation.source().hasPermission("tropicube.admin.diagnostic");
    }
}
