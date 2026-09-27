package fr.tropicube.fallenkingdoms.game;

/** Walks the block cells crossed by a bounded movement segment. */
final class MovementPath {
    private static final int MAX_CELLS = 64;

    private MovementPath() { }

    static boolean crosses(double fromX, double fromY, double fromZ,
                           double toX, double toY, double toZ, BlockPredicate predicate) {
        int x = floor(fromX);
        int y = floor(fromY);
        int z = floor(fromZ);
        int endX = floor(toX);
        int endY = floor(toY);
        int endZ = floor(toZ);
        double deltaX = toX - fromX;
        double deltaY = toY - fromY;
        double deltaZ = toZ - fromZ;
        int stepX = Integer.compare(endX, x);
        int stepY = Integer.compare(endY, y);
        int stepZ = Integer.compare(endZ, z);
        double nextX = firstBoundary(fromX, deltaX, x, stepX);
        double nextY = firstBoundary(fromY, deltaY, y, stepY);
        double nextZ = firstBoundary(fromZ, deltaZ, z, stepZ);
        double intervalX = interval(deltaX, stepX);
        double intervalY = interval(deltaY, stepY);
        double intervalZ = interval(deltaZ, stepZ);

        for (int visited = 0; visited < MAX_CELLS; visited++) {
            if (predicate.test(x, y, z) || predicate.test(x, y - 1, z)) return true;
            if (x == endX && y == endY && z == endZ) return false;
            double nextBoundary = Math.min(nextX, Math.min(nextY, nextZ));
            if (nextX == nextBoundary) {
                x += stepX;
                nextX += intervalX;
            }
            if (nextY == nextBoundary) {
                y += stepY;
                nextY += intervalY;
            }
            if (nextZ == nextBoundary) {
                z += stepZ;
                nextZ += intervalZ;
            }
        }
        return true;
    }

    private static int floor(double value) {
        return (int) Math.floor(value);
    }

    private static double firstBoundary(double from, double delta, int block, int step) {
        if (step > 0) return (block + 1.0 - from) / delta;
        if (step < 0) return (from - block) / -delta;
        return Double.POSITIVE_INFINITY;
    }

    private static double interval(double delta, int step) {
        return step == 0 ? Double.POSITIVE_INFINITY : Math.abs(1.0 / delta);
    }

    @FunctionalInterface
    interface BlockPredicate {
        boolean test(int x, int y, int z);
    }
}
