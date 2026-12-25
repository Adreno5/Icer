package adreno.turneler.test;

import adreno.turneler.client.TurnelerClient;
import adreno.turneler.client.RideTimings;
import adreno.turneler.client.mixin.WebContactAccessor;
import java.util.ArrayList;
import java.util.Collections;
import java.util.concurrent.ConcurrentHashMap;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.screenshot.TestScreenshotOptions;
import net.minecraft.world.entity.vehicle.boat.AbstractBoat;
import org.slf4j.LoggerFactory;

/** Isolated single-player capture. This entrypoint is absent from the normal mod jar. */
public final class BoatRide implements FabricClientGameTest {
    @Override
    public void runTest(ClientGameTestContext ctx) {
        try (var world = ctx.worldBuilder().create()) {
            var server = world.getServer();
            if ("water".equals(System.getenv("ICER_TEST_SECTION"))) {
                server.runCommand("tp @p 0.5 81 0.5 0 12");
                world.getConnection().waitForChunksDownload();
                server.runCommand("summon minecraft:oak_boat 0.5 81 0.5");
                server.runCommand("ride @p mount @e[type=minecraft:oak_boat,sort=nearest,limit=1]");
                ctx.waitFor(c -> c.player.getVehicle() instanceof AbstractBoat);
                checkWater(ctx, world.getServer()::runCommand);
                return;
            }
            server.runCommand("time set day");
            server.runOnServer(s -> {
                for (int x = -3; x <= 1; x++)
                    for (int z = -1; z <= 10; z++) s.overworld().getChunk(x, z);
            });
            server.runCommand("fill -15 80 -8 15 80 165 minecraft:dirt");
            server.runCommand("fill 0 80 -6 0 80 15 minecraft:blue_ice");
            server.runCommand("fill -2 80 16 2 80 161 minecraft:packed_ice");
            server.runCommand("fill -48 80 24 -2 80 39 minecraft:ice");
            server.runCommand("fill -3 81 17 -3 81 22 minecraft:purple_stained_glass");
            server.runCommand("setblock 0 81 84 minecraft:cobweb");
            server.runCommand("tp @p 0.5 81 0.5 0 10");
            world.getConnection().waitForChunksDownload();
            ctx.runOnClient(c -> {
                TurnelerClient.INSTANCE.getConfig().setIcerHorizon(72);
                TurnelerClient.INSTANCE.getConfig().setShowMinimap(true);
                TurnelerClient.INSTANCE.getConfig().setHudHidden(false);
            });
            var samples = new ConcurrentHashMap<String, java.util.List<Long>>();
            long[] previousFrame = {0};
            RideTimings.sample = (label, ns) -> {
                samples.computeIfAbsent(label, k -> Collections.synchronizedList(new ArrayList<>())).add(ns);
                if (label.equals("overlay")) {
                    long now = System.nanoTime();
                    if (previousFrame[0] != 0)
                        samples.computeIfAbsent("frame", k -> Collections.synchronizedList(new ArrayList<>()))
                            .add(now - previousFrame[0]);
                    previousFrame[0] = now;
                }
            };
            server.runCommand("summon minecraft:oak_boat 0.5 81 0.5");
            server.runCommand("ride @p mount @e[type=minecraft:oak_boat,sort=nearest,limit=1]");
            ctx.waitFor(c -> c.player.getVehicle() instanceof AbstractBoat);
            ctx.waitTicks(14);
            capture(ctx, "single");
            ctx.waitFor(c -> c.player.getVehicle().getZ() > 21, 300);
            capture(ctx, "junction");
            ctx.waitFor(c -> c.player.getVehicle().getZ() > 53, 150);
            capture(ctx, "speed");
            ctx.runOnClient(c -> {
                var boat = c.player.getVehicle();
                if (Math.abs(boat.getX() - .5) > 2.5) throw new AssertionError("Boat chose side branch");
                if (TurnelerClient.INSTANCE.getPilot().getMapReading() == null)
                    throw new AssertionError("Missing minimap");
            });
            ctx.waitFor(c -> c.player.getVehicle().getZ() > 74, 150);
            capture(ctx, "web");
            ctx.waitFor(c -> {
                var boat = c.player.getVehicle();
                if (((WebContactAccessor) boat).turneler$getStuckMultiplier().x == .25)
                    throw new AssertionError("Cobweb caught hull at " + boat.position());
                return boat.getZ() > 91;
            }, 150);
            capture(ctx, "past_web");
            RideTimings.sample = null;
            samples.forEach((name, list) -> {
                if (name.equals("async") || name.startsWith("miss.")) {
                    LoggerFactory.getLogger(BoatRide.class).info("Perf background {}={} ticks={}",
                        name, list.size(), samples.get("plan").size());
                    return;
                }
                var times = list.stream().skip(12).sorted().mapToDouble(n -> n / 1e6).toArray();
                if (times.length > 0) LoggerFactory.getLogger(BoatRide.class)
                    .info("Perf {} n={} p50={}ms p95={}ms max={}ms", name, times.length,
                        times[times.length / 2], times[(int)(times.length * .95)], times[times.length - 1]);
            });
            server.runCommand("ride @p dismount");
            server.runCommand("kill @e[type=minecraft:oak_boat]");
            server.runCommand("fill -5 80 -8 5 81 40 minecraft:air");
            server.runCommand("fill 0 80 -6 0 80 0 minecraft:packed_ice");
            server.runCommand("fill 2 80 2 2 80 5 minecraft:ice");
            server.runCommand("fill 3 80 7 3 80 9 minecraft:blue_ice");
            server.runCommand("fill 2 80 11 2 80 40 minecraft:packed_ice");
            server.runCommand("fill 1 81 3 1 83 3 minecraft:prismarine");
            server.runCommand("fill 4 81 8 4 83 8 minecraft:prismarine");
            server.runCommand("tp @p 0.5 81 1.44 0 15");
            server.runCommand("summon minecraft:oak_boat 0.5 81 1.44");
            server.runCommand("ride @p mount @e[type=minecraft:oak_boat,sort=nearest,limit=1]");
            ctx.waitFor(c -> c.player.getVehicle() instanceof AbstractBoat && c.player.getVehicle().getZ() < 3);
            ctx.waitTicks(8);
            capture(ctx, "rim");
            ctx.waitFor(c -> {
                var boat = c.player.getVehicle();
                if (boat.getY() < 80.99999) throw new AssertionError("Fell off the ice " + boat.position());
                return boat.getZ() > 15;
            }, 200);
            capture(ctx, "rim_exit");
            server.runCommand("ride @p dismount");
            server.runCommand("kill @e[type=minecraft:oak_boat]");
            server.runCommand("fill -5 80 -8 5 84 44 minecraft:air");
            server.runCommand("fill -1 80 -6 1 80 -1 minecraft:gold_block");
            server.runCommand("fill 0 80 0 0 80 44 minecraft:blue_ice");
            server.runCommand("fill -3 76 0 -1 76 41 minecraft:packed_ice");
            server.runCommand("fill 1 76 0 3 76 41 minecraft:packed_ice");
            server.runCommand("setblock 0 81 3 minecraft:white_candle[candles=2]");
            server.runCommand("setblock 0 81 5 minecraft:iron_bars");
            server.runCommand("setblock 0 81 8 minecraft:iron_bars");
            server.runCommand("setblock 0 81 10 minecraft:cake");
            server.runCommand("tp @p 0.5 81 0.35 0 12");
            server.runCommand("summon minecraft:oak_boat 0.5 81 0.35");
            server.runCommand("ride @p mount @e[type=minecraft:oak_boat,sort=nearest,limit=1]");
            ctx.waitFor(c -> c.player.getVehicle() instanceof AbstractBoat && c.player.getVehicle().getZ() < 2);
            ctx.waitTicks(6);
            capture(ctx, "candles");
            ctx.waitFor(c -> {
                var boat = c.player.getVehicle();
                if (boat.getY() < 80.99999) throw new AssertionError("Chose the lower road " + boat.position());
                return boat.getZ() > 4;
            }, 180);
            capture(ctx, "bars");
            ctx.waitFor(c -> {
                var boat = c.player.getVehicle();
                if (boat.getY() < 80.99999) throw new AssertionError("Lost ice at cake " + boat.position());
                return boat.getZ() > 16;
            }, 220);
            capture(ctx, "cake_exit");
            server.runCommand("ride @p dismount");
            server.runCommand("kill @e[type=minecraft:oak_boat]");
            server.runCommand("fill -5 75 -8 5 84 44 minecraft:air");
            server.runCommand("fill 0 80 -4 0 80 3 minecraft:blue_ice");
            server.runCommand("fill 1 79 7 1 79 11 minecraft:packed_ice");
            server.runCommand("fill 3 77 15 3 77 19 minecraft:ice");
            server.runCommand("fill 2 76 23 2 76 39 minecraft:blue_ice");
            server.runCommand("tp @p 0.5 81 0.5 0 12");
            server.runCommand("summon minecraft:oak_boat 0.5 81 0.5");
            server.runCommand("ride @p mount @e[type=minecraft:oak_boat,sort=nearest,limit=1]");
            ctx.waitFor(c -> c.player.getVehicle() instanceof AbstractBoat && c.player.getVehicle().getZ() < 3);
            ctx.waitFor(c -> c.player.getVehicle().getZ() > 4.65, 170);
            capture(ctx, "drop");
            ctx.waitFor(c -> {
                var boat = c.player.getVehicle();
                if (boat.getY() < 76.99999) throw new AssertionError("Missed landing " + boat.position());
                return boat.getZ() > 26 && boat.getY() == 77.0;
            }, 220);
            capture(ctx, "drop_exit");
            checkWater(ctx, server::runCommand);
            // An unobstructed packed-ice straight with a faster strip to one side.
            // The actual boat, not just the sketch, should settle on the blue strip.
            server.runCommand("ride @p dismount");
            server.runCommand("kill @e[type=minecraft:oak_boat]");
            server.runCommand("fill -6 75 -8 6 84 100 minecraft:air");
            server.runCommand("fill -6 80 -6 6 80 100 minecraft:packed_ice");
            server.runCommand("fill 1 80 5 4 80 100 minecraft:blue_ice");
            server.runCommand("tp @p 0.5 81 0.5 0 12");
            server.runCommand("summon minecraft:oak_boat 0.5 81 0.5");
            server.runCommand("ride @p mount @e[type=minecraft:oak_boat,sort=nearest,limit=1]");
            ctx.waitFor(c -> c.player.getVehicle() instanceof AbstractBoat && c.player.getVehicle().getZ() < 3);
            ctx.waitFor(c -> c.player.getVehicle().getZ() > 32, 150);
            ctx.runOnClient(c -> {
                var boat = c.player.getVehicle();
                if (boat.getX() < 1.6875 || boat.getX() > 4.3125)
                    throw new AssertionError("Hull missed faster ice " + boat.position());
            });
            capture(ctx, "blue_lane");
        } finally {
            RideTimings.sample = null;
        }
    }

    private interface Commands { void runCommand(String command); }

    private static void checkWater(ClientGameTestContext ctx, Commands server) {
            for (boolean lift : new boolean[]{false, true}) {
                server.runCommand("ride @p dismount");
                server.runCommand("kill @e[type=minecraft:oak_boat]");
                server.runCommand("fill -5 74 -8 5 84 44 minecraft:air");
                server.runCommand("fill -3 78 -5 3 78 21 minecraft:stone");
                server.runCommand("fill -3 79 -5 3 79 21 minecraft:glass");
                server.runCommand("fill -2 79 -4 2 79 20 minecraft:water");
                if (lift) {
                    server.runCommand("fill -2 81 4 2 81 21 minecraft:blue_ice");
                    server.runCommand("fill -2 78 -4 2 78 3 minecraft:soul_sand");
                } else server.runCommand("fill -2 78 -4 2 78 3 minecraft:magma_block");
                server.runCommand("fill -2 79 -4 2 79 3 minecraft:bubble_column[drag=" + !lift + "]");
                server.runCommand("tp @p 0.5 79.52 0.5 0 12");
                server.runCommand("summon minecraft:oak_boat 0.5 79.52 0.5");
                server.runCommand("ride @p mount @e[type=minecraft:oak_boat,sort=nearest,limit=1]");
                ctx.waitFor(c -> c.player.getVehicle() instanceof AbstractBoat && c.player.getVehicle().getZ() < 3);
                ctx.waitTicks(12);
                capture(ctx, lift ? "up" : "down");
                ctx.waitFor(c -> {
                    var boat = c.player.getVehicle();
                    if (boat == null) throw new AssertionError("Ejected by bubble column");
                    return boat.getZ() > 9 && (lift ? boat.getY() == 82.0 : boat.getY() > 79.0);
                }, 220);
                capture(ctx, lift ? "up_exit" : "down_exit");
            }
    }
    private static void capture(ClientGameTestContext ctx, String name) {
        var path = ctx.takeScreenshot(TestScreenshotOptions.of(name));
        ctx.runOnClient(c -> {
            var boat = c.player.getVehicle();
            var reading = TurnelerClient.INSTANCE.getPilot().getMapReading();
            if (reading != null && reading.getRoute() != null) {
                var route = reading.getRoute();
                LoggerFactory.getLogger(BoatRide.class).info("Plan web={} route={} near={} last={}",
                    reading.getTerrain().webAt(0, 84), route.getLength(),
                    route.getPoints().stream().filter(p -> Math.abs(p.getZ() - 84) < .3).toList(),
                    reading.getTrajectory().isEmpty() ? null : reading.getTrajectory().getLast());
            }
            LoggerFactory.getLogger(BoatRide.class).info("Ride {} x={} y={} z={} v={} hud={}", path,
                boat.getX(), boat.getY(), boat.getZ(), boat.getDeltaMovement(), TurnelerClient.INSTANCE.getPilot().getDisplay());
        });
    }
}
