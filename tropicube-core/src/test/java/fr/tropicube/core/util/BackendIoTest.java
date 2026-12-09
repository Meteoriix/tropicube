package fr.tropicube.core.util;

import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BackendIoTest {
    @Test
    void drainsAcceptedOperationsInOrderAndRejectsLateSubmissions() throws Exception {
        Plugin plugin = (Plugin) Proxy.newProxyInstance(Plugin.class.getClassLoader(), new Class<?>[]{Plugin.class},
                (proxy, method, arguments) -> {
                    if (method.getName().equals("getName")) return "test-backend";
                    throw new UnsupportedOperationException(method.getName());
                });
        try (var io = new BackendIo(plugin)) {
            List<Integer> writes = new ArrayList<>();
            var first = io.submit(() -> writes.add(1));
            var second = io.submit(() -> writes.add(2));
            var read = io.supply(() -> List.copyOf(writes));

            assertTrue(io.drain(Duration.ofSeconds(5)));
            first.get(1, TimeUnit.SECONDS);
            second.get(1, TimeUnit.SECONDS);
            assertEquals(List.of(1, 2), read.get(1, TimeUnit.SECONDS));
            assertTrue(io.submit(() -> writes.add(3)).isCompletedExceptionally());
        }
    }
}
