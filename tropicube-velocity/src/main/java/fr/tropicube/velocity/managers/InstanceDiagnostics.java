package fr.tropicube.velocity.managers;

/** Counts completed operations for one template since Velocity started. */
final class InstanceDiagnostics {
    private long ready;
    private long creationFailures;
    private long totalReadyMillis;
    private long lastReadyMillis;
    private long transferring;
    private long transferred;
    private long transferFailures;

    synchronized void creation(long millis, boolean success) {
        if (success) {
            ready++;
            totalReadyMillis += millis;
            lastReadyMillis = millis;
        } else {
            creationFailures++;
        }
    }

    synchronized void startTransfer() {
        transferring++;
    }

    synchronized void finishTransfer(boolean success) {
        transferring--;
        if (success) transferred++;
        else transferFailures++;
    }

    synchronized Snapshot snapshot() {
        return new Snapshot(ready, creationFailures, lastReadyMillis,
                ready == 0 ? 0 : totalReadyMillis / ready, transferring, transferred, transferFailures);
    }

    record Snapshot(long ready, long creationFailures, long lastReadyMillis,
                    long averageReadyMillis, long transferring, long transferred, long transferFailures) {}
}
