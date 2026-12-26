package net.gta5phone;

import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.registry.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Generates and protects a 3x-scaled replica of the race track shown in image_f1517c.jpg.
 * Interacts safely with benefactor:panto / pico:duo via registry lookup (no hard compile dependency).
 */
public final class RaceTrackManager {
    public record Checkpoint(double x, double y, double z, float yawToNext) {
        public Vec3d pos() {
            return new Vec3d(x, y, z);
        }
    }

    public record GridSlot(double x, double y, double z, float yaw) {
    }

    // Track coordinate bounds (relative to origin) at 3x scale (~192 x 168 blocks)
    private static final int MIN_X = -96;
    private static final int MAX_X = 96;
    private static final int MIN_Z = -84;
    private static final int MAX_Z = 84;
    private static final int WALL_HEIGHT = 3;

    // Road half-width in blocks (3x wider track -> ~18 blocks wide road!)
    private static final double ROAD_HALF_W = 9.0;

    // Track centerline waypoints (loop clockwise starting at right straight heading north -Z)
    private static final double[][] CENTERLINE = new double[][]{
            { 68,  34}, // start grid straight (south)
            { 68, -28}, // start/finish -> north straight
            { 48, -62}, // sweeping top-right corner
            {-18, -64}, // top straight
            {-66, -54}, // top-left corner
            {-68,  34}, // left straight (white braking stripes)
            {-50,  56}, // bottom-left hairpin
            {-12,  14}, // middle S-bend apex (up-right)
            {  8,   8}, // middle crest
            { 32,  52}, // bottom-right hairpin entry
            { 56,  60}, // bottom-right hairpin exit
            { 68,  46}  // back to start straight
    };

    private static final BlockState[] WALL_COLORS = new BlockState[]{
            Blocks.BLUE_CONCRETE.getDefaultState(),
            Blocks.RED_CONCRETE.getDefaultState(),
            Blocks.YELLOW_CONCRETE.getDefaultState(),
            Blocks.GREEN_CONCRETE.getDefaultState()
    };

    private static volatile BlockPos arenaOrigin = null;
    private static volatile boolean arenaBuilt = false;
    private static volatile List<Checkpoint> checkpoints = List.of();
    private static volatile List<GridSlot> gridSlots = List.of();

    private static volatile boolean raceActiveOnServer = false;
    private static volatile long serverStartTick = 0L;

    private RaceTrackManager() {
    }

    public static boolean isProtected(BlockPos pos) {
        BlockPos origin = arenaOrigin;
        if (origin == null || pos == null) {
            return false;
        }
        int dx = pos.getX() - origin.getX();
        int dz = pos.getZ() - origin.getZ();
        int dy = pos.getY() - origin.getY();
        return dx >= MIN_X - 4 && dx <= MAX_X + 4
                && dz >= MIN_Z - 4 && dz <= MAX_Z + 4
                && dy >= -3 && dy <= WALL_HEIGHT + 10;
    }

    public static BlockPos getArenaOrigin() {
        return arenaOrigin;
    }

    public static List<Checkpoint> getCheckpoints() {
        return checkpoints;
    }

    public static List<GridSlot> getGridSlots() {
        return gridSlots;
    }

    public static boolean isRaceActive() {
        return raceActiveOnServer;
    }

    public static void ensureTrackAndStart(MinecraftServer server, ServerPlayerEntity host) {
        if (server == null || host == null) {
            return;
        }
        ServerWorld world = host.getServerWorld();
        if (!arenaBuilt || arenaOrigin == null) {
            int oy = Math.max(world.getBottomY() + 16, Math.min(world.getTopY() - 24, host.getBlockY() + 24));
            BlockPos origin = new BlockPos(host.getBlockX(), oy, host.getBlockZ());
            buildTrack(world, origin);
        }

        // Compute starting grid (2 per row, staggered behind finish line at z = +16..+44 facing north)
        spawnIntoRace(world, host, 0);
        raceActiveOnServer = true;
        serverStartTick = server.getTicks();
    }

    public static void buildTrack(ServerWorld world, BlockPos origin) {
        arenaOrigin = origin;
        int oy = origin.getY();
        BlockPos.Mutable m = new BlockPos.Mutable();

        BlockState yellow = Blocks.YELLOW_CONCRETE.getDefaultState();
        BlockState gray = Blocks.GRAY_CONCRETE.getDefaultState();
        BlockState grass = Blocks.GREEN_CONCRETE.getDefaultState();
        BlockState white = Blocks.WHITE_CONCRETE.getDefaultState();
        BlockState black = Blocks.BLACK_CONCRETE.getDefaultState();
        BlockState red = Blocks.RED_CONCRETE.getDefaultState();
        BlockState air = Blocks.AIR.getDefaultState();

        // Build arena floor and perimeter walls
        for (int dx = MIN_X; dx <= MAX_X; dx++) {
            for (int dz = MIN_Z; dz <= MAX_Z; dz++) {
                boolean inside = isInsideArenaFootprint(dx, dz);
                if (!inside) {
                    continue;
                }
                int wx = origin.getX() + dx;
                int wz = origin.getZ() + dz;

                boolean outerBorder = isOuterBorder(dx, dz);
                double roadDist = distanceToCenterline(dx, dz);
                boolean onRoad = roadDist <= ROAD_HALF_W;
                boolean innerGrass = isInsideGrassIsland(dx, dz);

                BlockState floor;
                if (onRoad) {
                    // Checkered start/finish line across right straight (dx in [59..77], dz in [-4..-1])
                    if (dx >= 59 && dx <= 77 && dz >= -4 && dz <= -1) {
                        floor = (((dx + dz) & 1) == 0) ? white : black;
                    } else if (dx >= 59 && dx <= 77 && dz >= 4 && dz <= 44 && ((dz / 3) % 2 == 0)) {
                        // White starting grid stripes (right straight before finish line)
                        floor = white;
                    } else if (dx >= -77 && dx <= -59 && dz >= -30 && dz <= 18 && ((dz / 3) % 2 == 0)) {
                        // White braking stripes on left straight
                        floor = white;
                    } else {
                        floor = gray;
                    }
                } else if (roadDist <= ROAD_HALF_W + 1.8 && isCurbZone(dx, dz)) {
                    // Red & white apex curbs on corners
                    floor = (((dx + dz) / 2) % 2 == 0) ? red : white;
                } else if (innerGrass) {
                    floor = grass;
                } else {
                    floor = yellow;
                }

                // Clear head space & place floor
                m.set(wx, oy, wz);
                world.setBlockState(m, floor, Block.NOTIFY_LISTENERS);
                for (int h = 1; h <= WALL_HEIGHT + 2; h++) {
                    m.set(wx, oy + h, wz);
                    world.setBlockState(m, air, Block.NOTIFY_LISTENERS);
                }

                // Colorful striped perimeter wall or inner island wall
                if (outerBorder || isGrassIslandBorder(dx, dz)) {
                    int stripeIdx = Math.floorMod((dx + dz) / 3, WALL_COLORS.length);
                    BlockState wall = WALL_COLORS[stripeIdx];
                    for (int h = 1; h <= WALL_HEIGHT; h++) {
                        m.set(wx, oy + h, wz);
                        world.setBlockState(m, wall, Block.NOTIFY_LISTENERS);
                    }
                }
            }
        }

        // Compute ordered checkpoints & grid slots in world coordinates
        List<Checkpoint> cps = new ArrayList<>();
        double[][] cpCoords = new double[][]{
                { 68, -14}, // CP 0: just past start line
                { 52, -56}, // CP 1: top-right sweep
                {-18, -64}, // CP 2: top straight
                {-68, -22}, // CP 3: left straight
                {-52,  52}, // CP 4: bottom-left hairpin
                { -4,  10}, // CP 5: middle chicane crest
                { 44,  58}, // CP 6: bottom-right hairpin
                { 68,   6}  // CP 7: final approach / lap finish
        };
        for (int i = 0; i < cpCoords.length; i++) {
            double[] cur = cpCoords[i];
            double[] nxt = cpCoords[(i + 1) % cpCoords.length];
            float yaw = computeYaw(cur[0], cur[1], nxt[0], nxt[1]);
            cps.add(new Checkpoint(origin.getX() + cur[0], oy + 1.0, origin.getZ() + cur[1], yaw));
        }
        checkpoints = cps;

        // 16 starting slots, 2 per row (like image_f5df89.jpg)
        List<GridSlot> slots = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            int row = i / 2;
            int col = i % 2;
            double sx = origin.getX() + (col == 0 ? 63.5 : 72.5);
            double sz = origin.getZ() + 8.0 + row * 6.0 + (col == 1 ? 1.5 : 0.0);
            slots.add(new GridSlot(sx, oy + 1.0, sz, 180.0f)); // facing north (-Z)
        }
        gridSlots = slots;
        arenaBuilt = true;
    }

    public static Entity spawnRaceCar(ServerWorld world, double x, double y, double z, float yaw) {
        String[] candidates = new String[]{"benefactor:panto", "pico:duo"};
        for (String idStr : candidates) {
            Optional<EntityType<?>> opt = Registries.ENTITY_TYPE.getOrEmpty(Identifier.of(idStr));
            if (opt.isPresent()) {
                Entity car = opt.get().create(world);
                if (car != null) {
                    car.refreshPositionAndAngles(x, y, z, yaw, 0.0f);
                    world.spawnEntity(car);
                    return car;
                }
            }
        }
        return null;
    }

    public static void spawnIntoRace(ServerWorld world, ServerPlayerEntity player, int slotIndex) {
        if (gridSlots.isEmpty()) {
            return;
        }
        GridSlot slot = gridSlots.get(Math.floorMod(slotIndex, gridSlots.size()));
        player.teleport(world, slot.x(), slot.y(), slot.z(), slot.yaw(), 0.0f);
        Entity car = spawnRaceCar(world, slot.x(), slot.y(), slot.z(), slot.yaw());
        if (car != null) {
            player.startRiding(car, true);
        }
    }

    public static void respawnPlayerAtCheckpoint(ServerWorld world, ServerPlayerEntity player, int checkpointIndex) {
        if (checkpoints.isEmpty()) {
            return;
        }
        int idx = Math.floorMod(checkpointIndex, checkpoints.size());
        Checkpoint cp = checkpoints.get(idx);
        player.teleport(world, cp.x(), cp.y(), cp.z(), cp.yawToNext(), 0.0f);
        Entity car = spawnRaceCar(world, cp.x(), cp.y(), cp.z(), cp.yawToNext());
        if (car != null) {
            player.startRiding(car, true);
        }
    }

    public static void tickServer(MinecraftServer server) {
        // Lightweight hook — ready for full multiplayer synchronization later
        if (!raceActiveOnServer || arenaOrigin == null) {
            return;
        }
        if (server.getTicks() - serverStartTick > 20L * 60L * 30L) {
            raceActiveOnServer = false;
        }
    }

    private static boolean isInsideArenaFootprint(int dx, int dz) {
        // Rectangular base matching image_f1517c.jpg with upper-right & lower-left step-ins
        if (dx < MIN_X || dx > MAX_X || dz < MIN_Z || dz > MAX_Z) {
            return false;
        }
        // Upper-right cutout
        if (dx > 38 && dz < -68) {
            return false;
        }
        // Lower-left cutout
        if (dx < -22 && dz > 62) {
            return false;
        }
        return true;
    }

    private static boolean isOuterBorder(int dx, int dz) {
        return !isInsideArenaFootprint(dx - 1, dz)
                || !isInsideArenaFootprint(dx + 1, dz)
                || !isInsideArenaFootprint(dx, dz - 1)
                || !isInsideArenaFootprint(dx, dz + 1);
    }

    private static boolean isInsideGrassIsland(int dx, int dz) {
        // Inner L-shaped green grass island matching image_f1517c.jpg
        boolean topBar = (dx >= -44 && dx <= 46 && dz >= -42 && dz <= -26);
        boolean rightLeg = (dx >= 28 && dx <= 46 && dz >= -42 && dz <= 24);
        boolean leftLeg = (dx >= -44 && dx <= -28 && dz >= -42 && dz <= 6);
        return topBar || rightLeg || leftLeg;
    }

    private static boolean isGrassIslandBorder(int dx, int dz) {
        if (!isInsideGrassIsland(dx, dz)) {
            return false;
        }
        return !isInsideGrassIsland(dx - 1, dz)
                || !isInsideGrassIsland(dx + 1, dz)
                || !isInsideGrassIsland(dx, dz - 1)
                || !isInsideGrassIsland(dx, dz + 1);
    }

    private static boolean isCurbZone(int dx, int dz) {
        // Red & white apex curbs near the signature corners
        return (dx > 28 && dx < 62 && dz < -36)
                || (dx < -38 && dz > 18 && dz < 60)
                || (dx > -22 && dx < 18 && dz > -8 && dz < 28)
                || (dx > 16 && dx < 60 && dz > 26 && dz < 66);
    }

    private static double distanceToCenterline(double px, double pz) {
        double best = Double.MAX_VALUE;
        for (int i = 0; i < CENTERLINE.length; i++) {
            double[] a = CENTERLINE[i];
            double[] b = CENTERLINE[(i + 1) % CENTERLINE.length];
            double d = pointToSegmentDist(px, pz, a[0], a[1], b[0], b[1]);
            if (d < best) {
                best = d;
            }
        }
        return best;
    }

    private static double pointToSegmentDist(double px, double pz, double ax, double az, double bx, double bz) {
        double abx = bx - ax;
        double abz = bz - az;
        double lenSq = abx * abx + abz * abz;
        if (lenSq < 1e-6) {
            return Math.hypot(px - ax, pz - az);
        }
        double t = MathHelper.clamp(((px - ax) * abx + (pz - az) * abz) / lenSq, 0.0, 1.0);
        double cx = ax + t * abx;
        double cz = az + t * abz;
        return Math.hypot(px - cx, pz - cz);
    }

    public static float computeYaw(double x1, double z1, double x2, double z2) {
        double dx = x2 - x1;
        double dz = z2 - z1;
        // Minecraft yaw: 0 = +Z (south), 90 = -X (west), 180 = -Z (north), -90 = +X (east)
        return (float) (Math.toDegrees(Math.atan2(-dx, dz)));
    }
}
