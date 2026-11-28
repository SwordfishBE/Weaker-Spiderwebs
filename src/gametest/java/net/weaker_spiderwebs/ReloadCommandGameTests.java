package net.weaker_spiderwebs;

import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.ServerPlayerSuggestionContext;
import net.minecraft.commands.SuggestionBox;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.server.permissions.LevelBasedPermissionSet;
import net.minecraft.server.permissions.PermissionSet;
import net.minecraft.server.players.ServerOpListEntry;

public class ReloadCommandGameTests {
    private static final String RELOAD = "weaker_spiderwebs reload";

    private static final class Feedback implements CommandSource {
        final List<String> messages = new ArrayList<>();
        public void sendSystemMessage(Component message) { messages.add(message.getString()); }
        public boolean acceptsSuccess() { return true; }
        public boolean acceptsFailure() { return true; }
        public boolean shouldInformAdmins() { return false; }
    }

    @GameTest
    public void reloadPermissionsFeedbackAndFailurePreservation(GameTestHelper helper) throws Exception {
        var path = Files.createTempFile("weaker-spiderwebs-reload-", ".json");
        try {
            Files.writeString(path, "{\"breakSpiderwebDelay\":750}");
            var active = new AtomicReference<>(new ModConfig(500));
            var commands = new Commands(dispatcher ->
                    ReloadCommand.register(dispatcher, path, (server, config) -> active.set(config)));
            Feedback feedback = new Feedback();
            var source = helper.getLevel().getServer().createCommandSourceStack().withSource(feedback);
            for (var level : List.of(LevelBasedPermissionSet.ALL, LevelBasedPermissionSet.MODERATOR)) {
                feedback.messages.clear();
                helper.assertTrue(run(commands, source.withPermission(level)) == 0
                        && !feedback.messages.isEmpty() && active.get().breakSpiderwebDelay() == 500,
                        "Denied reload must give feedback without applying config: " + level.level());
            }
            var operator = source.withPermission(LevelBasedPermissionSet.GAMEMASTER);
            int result = run(commands, operator);
            helper.assertTrue(result == 1 && active.get().breakSpiderwebDelay() == 750,
                    "Successful reload did not apply the new delay");
            helper.assertTrue(feedback.messages.getLast().equals(
                    "[Weaker Spiderwebs] Config reloaded. breakSpiderwebDelay: 750 ms."), "Wrong success feedback");
            for (String invalid : List.of("broken", "{\"breakSpiderwebDelay\":10001}")) {
                Files.writeString(path, invalid);
                result = run(commands, operator);
                helper.assertTrue(result == 0 && active.get().breakSpiderwebDelay() == 750,
                        "Failed reload replaced the active configuration");
                helper.assertTrue(Files.readString(path).equals(invalid), "Failed reload rewrote the file");
                helper.assertTrue(feedback.messages.getLast().startsWith("[Weaker Spiderwebs] Config reload failed."),
                        "Wrong failure feedback");
            }
            Files.delete(path);
            result = run(commands, operator);
            helper.assertTrue(result == 0 && active.get().breakSpiderwebDelay() == 750,
                    "Missing-file reload replaced the active configuration");
            helper.assertTrue(Files.notExists(path), "Reload unexpectedly created a default config");
            helper.succeed();
        } finally {
            Files.deleteIfExists(path);
        }
    }

    @GameTest
    public void liveCommandTreeRespectsVanillaPermissionLevels(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        var commands = server.getCommands();
        var player = helper.makeMockServerPlayerInLevel();
        helper.runBeforeTestEnd(() -> server.getPlayerList().remove(player));
        var ops = server.getPlayerList().getOps();
        var profile = player.nameAndId();
        try {
            for (var level : List.of(LevelBasedPermissionSet.ALL, LevelBasedPermissionSet.MODERATOR,
                    LevelBasedPermissionSet.GAMEMASTER)) {
                ops.add(new ServerOpListEntry(profile, level, false));
                boolean allowed = level == LevelBasedPermissionSet.GAMEMASTER;
                var packet = commands.suggestionBox().toPacket(player);
                var clientContext = new ServerPlayerSuggestionContext(player) {
                    @Override
                    public PermissionSet permissions() {
                        return super.permissions().union(SuggestionBox.ALLOW_RESTRICTED_COMMANDS);
                    }
                };
                var suggestions = SuggestionBox.fromPacket(packet)
                        .parse("weaker_spiderwebs ", clientContext)
                        .computeSuggestions().join().getList();
                helper.assertTrue(suggestions.stream().anyMatch(suggestion -> suggestion.getText().equals("reload"))
                        == allowed, "Command packet must respect " + level.level());
                var feedback = new Feedback();
                var source = player.createCommandSourceStack().withSource(feedback);
                helper.assertTrue(run(commands, source) == (allowed ? 1 : 0) && !feedback.messages.isEmpty(),
                        "Live command must respect " + level.level());
            }
            helper.assertTrue(run(commands, server.createCommandSourceStack().withSource(new Feedback())) == 1,
                    "Server console must still have access");
        } finally {
            ops.remove(profile);
        }
        helper.succeed();
    }

    private static int run(Commands commands, CommandSourceStack source) {
        int[] result = {0};
        commands.performPrefixedCommand(source.withCallback((success, value) -> {
            if (success) result[0] = value;
        }), RELOAD);
        return result[0];
    }
}
