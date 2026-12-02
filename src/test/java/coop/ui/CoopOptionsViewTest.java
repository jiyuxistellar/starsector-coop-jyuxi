package coop.ui;

import coop.config.CoopOptionsRegistry;
import coop.net.CoopConnectionRole;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Phase 28 milestone 3: the page's whole decision surface, with no engine anywhere near it. */
class CoopOptionsViewTest {

    private static final String PAUSE = CoopOptionsRegistry.PAUSE_ON_GUEST_SCREENS;
    private static final String EDITABLE_POLICY = CoopOptionsRegistry.ALLOW_GUEST_PAUSE;

    /** Reader over plain maps: policy values, pending flags, the local stack, and -D. */
    private static final class FakeReader implements CoopOptionsView.Reader {
        private final Map<String, String> policy = new HashMap<>();
        private final Map<String, String> local = new HashMap<>();
        private final Set<String> pending = new HashSet<>();
        private final Set<String> commandLine = new HashSet<>();
        private final Set<String> userFile = new HashSet<>();
        private boolean policyInstalled = true;

        @Override
        public String policyValue(String key) {
            if (!policyInstalled) {
                return null;
            }
            String value = policy.get(key);
            return value == null ? CoopOptionsRegistry.require(key).defaultValue() : value;
        }

        @Override
        public boolean policyPending(String key) {
            return pending.contains(key);
        }

        @Override
        public String localValue(String key) {
            String value = local.get(key);
            return value == null ? CoopOptionsRegistry.require(key).defaultValue() : value;
        }

        @Override
        public boolean commandLine(String key) {
            return commandLine.contains(key);
        }

        @Override
        public boolean userFile(String key) {
            return userFile.contains(key);
        }
    }

    private static CoopOptionsView.Row row(CoopOptionsView view, String key) {
        for (CoopOptionsView.Section section : view.sections()) {
            for (CoopOptionsView.Row row : section.rows()) {
                if (row.key().equals(key)) {
                    return row;
                }
            }
        }
        return null;
    }

    // ---- rows per role ---------------------------------------------------------------------------

    @Test
    void everyFileBackedKeyGetsARowAndNoCommandLineOnlyKeyDoes() {
        CoopOptionsView view = CoopOptionsView.of(CoopConnectionRole.HOST, true, new FakeReader());

        for (CoopOptionsRegistry.Option option : CoopOptionsRegistry.options()) {
            CoopOptionsView.Row row = row(view, option.key());
            if (option.dOnly()) {
                assertNull(row, option.key() + " is -D only and must not be offered as a setting");
            } else {
                assertNotNull(row, option.key() + " has no row");
            }
        }
    }

    @Test
    void theHostEditsPolicyAndTheGuestReadsIt() {
        CoopOptionsView hostView = CoopOptionsView.of(CoopConnectionRole.HOST, true, new FakeReader());
        CoopOptionsView guestView = CoopOptionsView.of(CoopConnectionRole.GUEST, true, new FakeReader());

        CoopOptionsView.Row hostRow = row(hostView, EDITABLE_POLICY);
        assertTrue(hostRow.editable());
        assertEquals(CoopOptionsView.Control.TOGGLE, hostRow.control());
        assertEquals(CoopOptionsView.TAG_CAMPAIGN, hostRow.sourceTag());

        CoopOptionsView.Row guestRow = row(guestView, EDITABLE_POLICY);
        assertFalse(guestRow.editable(), "the button is absent, not an error");
        assertEquals(CoopOptionsView.Control.NONE, guestRow.control());
        assertEquals(CoopOptionsView.TAG_HOST_SETTING, guestRow.sourceTag());
    }

    @Test
    void aClientThatHasNotStartedHostingStillOwnsItsOwnCampaignsRules() {
        CoopOptionsView view = CoopOptionsView.of(CoopConnectionRole.NONE, false, new FakeReader());

        assertTrue(row(view, EDITABLE_POLICY).editable(),
                "setting the rules before opening the session is the normal path");
    }

    @Test
    void aGuestStillEditsItsOwnLocalPreferences() {
        CoopOptionsView view = CoopOptionsView.of(CoopConnectionRole.GUEST, true, new FakeReader());

        assertTrue(row(view, CoopOptionsRegistry.HUD_CORNER).editable());
        assertEquals(CoopOptionsView.Control.CYCLE, row(view, CoopOptionsRegistry.HUD_CORNER).control());
    }

    @Test
    void launchRowsAreEditableOnlyWhileNoSessionIsRunning() {
        FakeReader reader = new FakeReader();

        assertFalse(row(CoopOptionsView.of(CoopConnectionRole.HOST, true, reader),
                CoopOptionsRegistry.PORT_MAPPING).editable());
        assertEquals(CoopOptionsView.NOTE_NEXT_LAUNCH,
                row(CoopOptionsView.of(CoopConnectionRole.HOST, true, reader),
                        CoopOptionsRegistry.PORT_MAPPING).note());
        assertTrue(row(CoopOptionsView.of(CoopConnectionRole.NONE, false, reader),
                CoopOptionsRegistry.PORT_MAPPING).editable());
    }

    @Test
    void aCommandLineValueIsReadOnlyWhereItIsTheValueInForce() {
        FakeReader reader = new FakeReader();
        reader.policyInstalled = false;
        reader.commandLine.add(EDITABLE_POLICY);
        reader.commandLine.add(CoopOptionsRegistry.HUD_CORNER);

        CoopOptionsView view = CoopOptionsView.of(CoopConnectionRole.HOST, false, reader);

        assertEquals(CoopOptionsView.TAG_COMMAND_LINE, row(view, EDITABLE_POLICY).sourceTag());
        assertFalse(row(view, EDITABLE_POLICY).editable());
        assertEquals(CoopOptionsView.TAG_COMMAND_LINE, row(view, CoopOptionsRegistry.HUD_CORNER).sourceTag());
        assertFalse(row(view, CoopOptionsRegistry.HUD_CORNER).editable());
    }

    /**
     * The -D is consulted once, when the campaign is seeded; from then on the campaign's own value
     * wins. Tagging the row "(command line)" named a source that did not supply the number on screen,
     * and locking it left the host unable to change a rule it owns.
     */
    @Test
    void aSeededPolicyRowIgnoresACommandLineThatNoLongerRulesIt() {
        FakeReader reader = new FakeReader();
        reader.policy.put(EDITABLE_POLICY, "true");
        reader.local.put(EDITABLE_POLICY, "false");
        reader.commandLine.add(EDITABLE_POLICY);
        reader.commandLine.add(CoopOptionsRegistry.HUD_CORNER);

        CoopOptionsView view = CoopOptionsView.of(CoopConnectionRole.HOST, false, reader);

        assertEquals("true", row(view, EDITABLE_POLICY).rawValue(), "the campaign's value is the one in force");
        assertEquals(CoopOptionsView.TAG_CAMPAIGN, row(view, EDITABLE_POLICY).sourceTag());
        assertTrue(row(view, EDITABLE_POLICY).editable(), "the host owns its campaign's rules");
        // Client tier is unchanged: there the command line really is the top of the stack.
        assertEquals(CoopOptionsView.TAG_COMMAND_LINE, row(view, CoopOptionsRegistry.HUD_CORNER).sourceTag());
        assertFalse(row(view, CoopOptionsRegistry.HUD_CORNER).editable());
    }

    @Test
    void aLocalOverrideIsTaggedAsTheUsersOwn() {
        FakeReader reader = new FakeReader();
        reader.userFile.add(CoopOptionsRegistry.HUD_CORNER);
        reader.local.put(CoopOptionsRegistry.HUD_CORNER, "BL");

        CoopOptionsView view = CoopOptionsView.of(CoopConnectionRole.NONE, false, reader);

        assertEquals(CoopOptionsView.TAG_LOCAL, row(view, CoopOptionsRegistry.HUD_CORNER).sourceTag());
        assertEquals("左下", row(view, CoopOptionsRegistry.HUD_CORNER).valueText());
        assertEquals(CoopOptionsView.TAG_DEFAULT,
                row(view, CoopOptionsRegistry.FEED_VERBOSITY).sourceTag());
    }

    // ---- notes -----------------------------------------------------------------------------------

    @Test
    void legacyPauseValueRemainsVisibleButCannotChangeFixedPageRules() {
        for (var role : CoopConnectionRole.values()) for (String value : new String[]{"true", "false"}) {
            FakeReader reader = new FakeReader();
            reader.policy.put(PAUSE, value); reader.pending.add(PAUSE);
            var row = row(CoopOptionsView.of(role, true, reader), PAUSE);
            assertEquals(value, row.rawValue());
            assertEquals(CoopOptionsView.Control.NONE, row.control());
            assertFalse(row.editable()); assertFalse(row.confirm());
            assertEquals("", row.pendingNote(), "legacy ACK state cannot imply a future pause rule change");
            assertEquals(CoopOptionsView.NOTE_FIXED_CORE_PAUSE, row.note());
        }
    }

    @Test
    void otherPendingPolicyChangesStillExplainTheirApplyBoundary() {
        FakeReader reader = new FakeReader();
        String key = CoopOptionsRegistry.RECONNECT_GRACE_SECONDS;
        reader.pending.add(key);
        var pending = row(CoopOptionsView.of(CoopConnectionRole.HOST, true, reader), key).pendingNote();
        assertTrue(pending.startsWith("等待生效"), pending);
        assertTrue(pending.contains("next drop"), pending);
    }

    @Test
    void inertKeysSayThatNothingReadsThemYet() {
        CoopOptionsView view = CoopOptionsView.of(CoopConnectionRole.HOST, false, new FakeReader());

        for (String key : CoopOptionsView.INERT_KEYS) {
            CoopOptionsView.Row row = row(view, key);
            if (key.equals(PAUSE)) assertEquals(CoopOptionsView.NOTE_FIXED_CORE_PAUSE, row.note());
            else assertTrue(row.note().startsWith("当前版本中暂未生效"), key + ": " + row.note());
        }
    }

    @Test
    void theTwoLaunchReadPolicyKeysSayWhereTheyAreActuallyRead() {
        CoopOptionsView view = CoopOptionsView.of(CoopConnectionRole.HOST, false, new FakeReader());

        for (String key : CoopOptionsView.LAUNCH_READ_POLICY_KEYS) {
            assertTrue(row(view, key).note().contains("启动时"), key);
        }
    }

    @Test
    void freeTextRowsPointAtTheSettingsFileInsteadOfPretendingToBeEditable() {
        CoopOptionsView view = CoopOptionsView.of(CoopConnectionRole.NONE, false, new FakeReader());

        CoopOptionsView.Row name = row(view, CoopOptionsRegistry.PLAYER_NAME);
        assertEquals(CoopOptionsView.Control.NONE, name.control());
        assertEquals(CoopOptionsView.NOTE_FILE_ONLY, name.note());
    }

    @Test
    void thePasswordIsNeverPrintedAndCanOnlyBeCleared() {
        FakeReader reader = new FakeReader();
        reader.local.put(CoopOptionsRegistry.PASSWORD, "hunter2");

        CoopOptionsView.Row row = row(CoopOptionsView.of(CoopConnectionRole.NONE, false, reader),
                CoopOptionsRegistry.PASSWORD);

        assertEquals("已设置", row.valueText());
        assertFalse(row.valueText().contains("hunter2"));
        assertEquals(CoopOptionsView.Control.CLEAR, row.control());
    }

    @Test
    void maxGuestsHasNoStepperBecauseItsBoundsLeaveNothingToChoose() {
        CoopOptionsView.Row row = row(CoopOptionsView.of(CoopConnectionRole.HOST, false,
                new FakeReader()), CoopOptionsRegistry.MAX_GUESTS);

        assertEquals(CoopOptionsView.Control.NONE, row.control());
    }

    // ---- button maths ----------------------------------------------------------------------------

    @Test
    void toggleCycleAndStepperProduceTheExpectedNextValue() {
        assertEquals("false", CoopOptionsView.nextValue(PAUSE, "true", 1));
        assertEquals("true", CoopOptionsView.nextValue(PAUSE, "false", 1));

        assertEquals("TL", CoopOptionsView.nextValue(CoopOptionsRegistry.HUD_CORNER, "TR", 1));
        assertEquals("BL", CoopOptionsView.nextValue(CoopOptionsRegistry.HUD_CORNER, "TR", -1));

        assertEquals("75", CoopOptionsView.nextValue(
                CoopOptionsRegistry.RECONNECT_GRACE_SECONDS, "60", 1));
        assertEquals("45", CoopOptionsView.nextValue(
                CoopOptionsRegistry.RECONNECT_GRACE_SECONDS, "60", -1));
    }

    @Test
    void theStepperStopsAtTheRegistryBounds() {
        assertNull(CoopOptionsView.nextValue(CoopOptionsRegistry.RECONNECT_GRACE_SECONDS, "0", -1));
        assertNull(CoopOptionsView.nextValue(CoopOptionsRegistry.RECONNECT_GRACE_SECONDS, "3600", 1));
        assertEquals("3600", CoopOptionsView.nextValue(
                CoopOptionsRegistry.RECONNECT_GRACE_SECONDS, "3590", 1));
    }

    @Test
    void aSingleValueEnumHasNothingToCycleTo() {
        assertNull(CoopOptionsView.nextValue(CoopOptionsRegistry.LOOT_SPLIT, "equal", 1));
    }

    // ---- confirmation ----------------------------------------------------------------------------

    @Test
    void onlyEditablePasswordClearAsksForConfirmation() {
        assertEquals(Set.of(CoopOptionsRegistry.PASSWORD),
                CoopOptionsView.CONFIRM_REQUIRED);

        assertEquals("", CoopOptionsView.confirmPrompt(PAUSE, "true"));
        assertTrue(CoopOptionsView.confirmPrompt(CoopOptionsRegistry.PASSWORD, "x")
                .contains("任何能够连接到房主端口的玩家都可能加入"));
        assertEquals("", CoopOptionsView.confirmPrompt(CoopOptionsRegistry.HUD_CORNER, "TR"));
    }

    // ---- review item 6: the two launch-read policy keys are display-only -------------------------

    @Test
    void theLaunchReadPolicyKeysHaveNoControlAndNoConfirm() {
        CoopOptionsView view = CoopOptionsView.of(CoopConnectionRole.HOST, false, new FakeReader());

        for (String key : CoopOptionsView.LAUNCH_READ_POLICY_KEYS) {
            CoopOptionsView.Row row = row(view, key);
            assertEquals(CoopOptionsView.Control.NONE, row.control(),
                    key + " renders read-only: nothing reads the synced value");
            assertFalse(row.editable(), key);
            assertFalse(CoopOptionsView.CONFIRM_REQUIRED.contains(key),
                    key + " has no control left to confirm");
            assertTrue(row.note().contains("启动时"), key + ": " + row.note());
        }
    }

    // ---- review item 4: what Reset actually touches -----------------------------------------------

    @Test
    void resetSweepsTheClientPreferencesAndLeavesTheConnectionSettingsAlone() {
        Set<String> keys = new HashSet<>(CoopOptionsView.resetKeys());

        assertEquals(Set.of(CoopOptionsRegistry.HUD_DISABLE, CoopOptionsRegistry.HUD_CORNER,
                CoopOptionsRegistry.FEED_VERBOSITY, CoopOptionsRegistry.PARTNER_COLOR,
                CoopOptionsRegistry.MARK_KEY, CoopOptionsRegistry.VIDEO_FALLBACK_ENABLED), keys);
        for (CoopOptionsRegistry.Option option
                : CoopOptionsRegistry.byTier(CoopOptionsRegistry.Tier.LAUNCH)) {
            assertFalse(keys.contains(option.key()),
                    option.key() + " is how this install reaches its partner and must survive a reset");
        }
    }

    @Test
    void theResetPromptNamesWhatMovesAndWhatDoesNot() {
        String guest = CoopOptionsView.resetPrompt(true);
        String host = CoopOptionsView.resetPrompt(false);

        for (String prompt : new String[]{guest, host}) {
            assertTrue(prompt.contains("联机状态显示位置"), prompt);
            assertTrue(prompt.contains("联机密码"), prompt);
            assertTrue(prompt.contains("不会更改"), prompt);
        }
        assertTrue(guest.contains("房主负责管理的战役规则不会更改"), guest);
        assertTrue(host.contains("本页第一部分中的战役规则将恢复为默认值"), host);
    }

    // ---- feed lines ------------------------------------------------------------------------------

    @Test
    void theFeedLineReadsDifferentlyOnEachSide() {
        assertEquals("联机：旧界面暂停设置（已停用）已设置为关闭。",
                CoopOptionsView.changeLine(PAUSE, "false", true));
        assertEquals("联机：房主将旧界面暂停设置（已停用）设置为关闭。",
                CoopOptionsView.changeLine(PAUSE, "false", false));
    }

    @Test
    void aResetGetsOneLineWithTheSameWordingOnBothSides() {
        assertEquals("联机：房主重置了战役规则。", CoopOptionsView.RESET_LINE);
    }

    @Test
    void partnerMarkerLabelUsesTheLaunchersAmericanEnglishSpelling() {
        assertEquals("联机伙伴标记颜色", CoopOptionsView.label(CoopOptionsRegistry.PARTNER_COLOR));
    }

    @Test
    void everyFileBackedKeyHasAPlayerFacingLabel() {
        for (CoopOptionsRegistry.Option option : CoopOptionsRegistry.fileBackedOptions()) {
            assertFalse(CoopOptionsView.label(option.key()).equals(option.key()),
                    option.key() + " has no label");
        }
    }
}
