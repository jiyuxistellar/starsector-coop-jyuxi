package coop.ui;

import coop.config.CoopOptionsRegistry;
import coop.net.CoopConnectionRole;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Phase 28 milestone 3: everything the coop options page decides, with no engine call in it.
 *
 * <p>Same split as {@link CoopSessionStatsView}: this class works out which rows exist, what each
 * one currently says, whether this client may change it and what pressing its button would do;
 * {@link CoopOptionsPage} maps the result onto widgets and does nothing else. If a value or a label
 * is wrong on screen, it is wrong here, and it is wrong in a unit test that needs no game.
 *
 * <h2>Who may edit what</h2>
 * <ul>
 *   <li><b>Policy</b> rows belong to the campaign and are edited by the client that owns it - which
 *   is everyone except a guest. A guest sees the value with {@link #TAG_HOST_SETTING} and no
 *   button, because "the button is absent, not an error" is the acceptance wording.</li>
 *   <li><b>Client</b> rows are local preferences and are always editable; they are written to
 *   {@code saves/common/coop_options.json.data}.</li>
 *   <li><b>Launch</b> rows are read before any session exists, so they are editable only while no
 *   session is running - changing one mid-session could not do anything but mislead.</li>
 *   <li>A key given as {@code -D} on the command line is read-only wherever the {@code -D} is the
 *   value in force, tagged {@link #TAG_COMMAND_LINE}: the command line is the top of the install
 *   precedence stack, and a page that let you "change" a value the next read would override is a
 *   lie. A policy key of a campaign that has already been seeded is the one case where the
 *   {@code -D} is <em>not</em> in force - the campaign's stored value wins over it - so that row
 *   stays a normal campaign row.</li>
 * </ul>
 *
 * <h2>What the page cannot do</h2>
 *
 * <p>The intel-button surface has buttons, not text fields, so free-text options (an address, a
 * name, a password) cannot be typed here. They render read-only with a pointer at the settings
 * file. The one exception is {@code coop.password}, which gets a single confirm-guarded
 * <em>Clear</em> button, because "I need to turn the password off" is the one text-setting change
 * that is urgent enough to be worth a button that needs no keyboard.
 */
public record CoopOptionsView(List<Section> sections) {

    public CoopOptionsView {
        sections = sections == null ? List.of() : List.copyOf(sections);
    }

    /** What pressing a row's button does. {@link #NONE} means the row renders without one. */
    public enum Control {
        NONE,
        /** Boolean: one button that flips it. */
        TOGGLE,
        /** Enum: one button that walks the allowed values in order. */
        CYCLE,
        /** Integer: a {@code -} and a {@code +} within the registry's bounds. */
        STEPPER,
        /** Text that can only be emptied, not typed: {@code coop.password}. */
        CLEAR
    }

    /** Where a row's displayed value came from, in the words the page prints. */
    public static final String TAG_COMMAND_LINE = "（启动参数）";
    public static final String TAG_HOST_SETTING = "（房主设置）";
    public static final String TAG_CAMPAIGN = "（当前战役）";
    public static final String TAG_LOCAL = "（本机设置）";
    public static final String TAG_DEFAULT = "（默认值）";

    /** The note on a launch row while a session is running. */
    public static final String NOTE_NEXT_LAUNCH = "下次启动游戏时生效";
    /** The note on a text row the page cannot edit. */
    public static final String NOTE_FIXED_CORE_PAUSE = "页面暂停规则已固定：角色/舰队/改装/货物/综合管理不暂停，情报/星图暂停。旧设置仅保留用于兼容。";
    public static final String NOTE_FILE_ONLY = "文本设置：请编辑 saves/common/coop_options.json.data";

    /** Section titles. */
    public static final String SECTION_POLICY = "战役规则（房主设置）";
    public static final String SECTION_CLIENT = "个人偏好";
    public static final String SECTION_LAUNCH = "连接设置（启动时读取）";

    /** Shown instead of the rows when the registry itself cannot be read. */
    public static final String UNAVAILABLE_LINE = "暂时无法读取联机模组设置。";

    /**
     * The keys a change to is worth stopping the player over. The set is short on purpose: a confirm
     * dialog on every row trains the player to dismiss it, which is the same as having none.
     */
    public static final Set<String> CONFIRM_REQUIRED = Set.of(CoopOptionsRegistry.PASSWORD);

    /**
     * Policy keys whose owning phase has not built, so the value is stored, synced and shown but
     * nothing reads it. Explicit rather than sniffed out of the description text, because the page
     * saying "this does nothing yet" has to be exactly right.
     */
    public static final Set<String> INERT_KEYS = Set.of(
            CoopOptionsRegistry.PAUSE_ON_GUEST_SCREENS,
            CoopOptionsRegistry.ALLOW_GUEST_PAUSE,
            CoopOptionsRegistry.ALLOW_MID_SESSION_JOIN,
            CoopOptionsRegistry.LOOT_SPLIT,
            CoopOptionsRegistry.INCOME_SPLIT,
            CoopOptionsRegistry.GUEST_COLONIZATION_CONSENT,
            CoopOptionsRegistry.FEED_VERBOSITY,
            CoopOptionsRegistry.PARTNER_COLOR);

    /**
     * Policy keys that are still read at launch by {@code CoopNetStartupConfig} rather than from the
     * campaign policy. They sync and display so both players can see what the session was configured
     * with, but the value in force on each install is that install's launch setting.
     */
    public static final Set<String> LAUNCH_READ_POLICY_KEYS = Set.of(
            CoopOptionsRegistry.MAX_GUESTS,
            CoopOptionsRegistry.RECONNECT_GRACE_SECONDS);

    /** Short, player-facing names. The registry's description is the long form. */
    private static final Map<String, String> LABELS = new LinkedHashMap<>();
    /** Stepper increments; a key that is absent (or 0) gets no stepper. */
    private static final Map<String, Integer> STEPS = new LinkedHashMap<>();

    static {
        LABELS.put(CoopOptionsRegistry.HOST_PORT, "房主端口");
        LABELS.put(CoopOptionsRegistry.CONNECT_HOST, "房主地址");
        LABELS.put(CoopOptionsRegistry.CONNECT_PORT, "房主端口");
        LABELS.put(CoopOptionsRegistry.PORT_MAPPING, "路由器端口映射");
        LABELS.put(CoopOptionsRegistry.PASSWORD, "联机密码");
        LABELS.put(CoopOptionsRegistry.PLAYER_NAME, "玩家显示名称");
        LABELS.put(CoopOptionsRegistry.MAX_GUESTS, "加入玩家上限");
        LABELS.put(CoopOptionsRegistry.RECONNECT_GRACE_SECONDS, "断线重连等待时间");
        LABELS.put(CoopOptionsRegistry.ALLOW_GUEST_PAUSE, "允许加入者暂停世界");
        LABELS.put(CoopOptionsRegistry.PAUSE_ON_GUEST_SCREENS, "旧界面暂停设置（已停用）");
        LABELS.put(CoopOptionsRegistry.ALLOW_MID_SESSION_JOIN, "允许中途加入联机");
        LABELS.put(CoopOptionsRegistry.LOOT_SPLIT, "战斗战利品分配");
        LABELS.put(CoopOptionsRegistry.INCOME_SPLIT, "殖民地收入分配");
        LABELS.put(CoopOptionsRegistry.GUEST_COLONIZATION_CONSENT, "加入者殖民前征求同意");
        LABELS.put(CoopOptionsRegistry.HUD_DISABLE, "隐藏联机状态显示");
        LABELS.put(CoopOptionsRegistry.HUD_CORNER, "联机状态显示位置");
        LABELS.put(CoopOptionsRegistry.FEED_VERBOSITY, "事件动态详细程度");
        LABELS.put(CoopOptionsRegistry.PARTNER_COLOR, "联机伙伴标记颜色");
        LABELS.put(CoopOptionsRegistry.ACCURATE_BALLISTICS,"实弹精确轨迹同步");
        LABELS.put(CoopOptionsRegistry.ACCURATE_MISSILES,"导弹精确轨迹同步");
        LABELS.put(CoopOptionsRegistry.ACCURATE_FIGHTERS,"战机精确位置同步");
        LABELS.put(CoopOptionsRegistry.MARK_KEY, "日志标记快捷键");
        LABELS.put(CoopOptionsRegistry.VIDEO_FALLBACK_ENABLED, "启用联机战斗视频观战回退");

        // 15 s is the granularity a reconnect window is actually chosen at; 1 s steps would mean 60
        // presses to cross the default. Ports get no stepper at all - nobody finds 7777 by clicking.
        STEPS.put(CoopOptionsRegistry.RECONNECT_GRACE_SECONDS, 15);
    }

    /** The label for {@code key}; falls back to the key itself for anything unlabelled. */
    public static String label(String key) {
        String label = LABELS.get(key);
        return label == null ? String.valueOf(key) : label;
    }

    /**
     * One line of state the page renders.
     *
     * @param key           the registry key
     * @param label         the short player-facing name
     * @param tier          which tier the row belongs to
     * @param valueText     the value as the player reads it ("on", "60 s", "not set")
     * @param rawValue      the same value as the registry stores it, for the button maths
     * @param sourceTag     where the value came from, in parentheses
     * @param editable      whether this client may change it here
     * @param control       which widget the page draws
     * @param confirm       whether the change goes behind a confirm dialog
     * @param pendingNote   "" unless a change is waiting for this key's apply boundary
     * @param note          a caveat worth printing under the row, or ""
     * @param description   the registry's long description, for the row's tooltip text
     */
    public record Row(String key, String label, CoopOptionsRegistry.Tier tier, String valueText,
                      String rawValue, String sourceTag, boolean editable, Control control,
                      boolean confirm, String pendingNote, String note, String description) {
        public Row {
            Objects.requireNonNull(key, "key");
        }
    }

    /** A tier's worth of rows, with the one-line explanation of what the tier means. */
    public record Section(String title, String subtitle, List<Row> rows) {
        public Section {
            rows = rows == null ? List.of() : List.copyOf(rows);
        }
    }

    /**
     * Everything the view needs to read, as four questions. Implemented over the live policy and
     * store by the page, and over plain maps by the tests.
     */
    public interface Reader {
        /** The campaign policy's current value for a policy key, or null when there is no policy. */
        String policyValue(String key);

        /** True when a policy change is waiting for its apply boundary. */
        boolean policyPending(String key);

        /** The install-level stack's value (command line, then files, then the default). */
        String localValue(String key);

        /** True when the key is set on the command line, which outranks anything editable here. */
        boolean commandLine(String key);

        /** True when this client's value for the key comes from the user's own settings file. */
        boolean userFile(String key);
    }

    /** Builds the page's model for one client, in one role, at one moment. */
    public static CoopOptionsView of(CoopConnectionRole role, boolean sessionActive, Reader reader) {
        Objects.requireNonNull(reader, "reader");
        boolean guest = role == CoopConnectionRole.GUEST;
        List<Section> sections = new ArrayList<>();
        sections.add(new Section(SECTION_POLICY, guest
                ? "由房主设置。此处显示当前联机战役采用的规则。"
                : "这些设置保存在当前战役存档中，不属于本机安装设置。",
                rows(CoopOptionsRegistry.Tier.POLICY, role, sessionActive, reader)));
        sections.add(new Section(SECTION_CLIENT, "仅影响本机，不会发送给联机伙伴。",
                rows(CoopOptionsRegistry.Tier.CLIENT, role, sessionActive, reader)));
        sections.add(new Section(SECTION_LAUNCH, sessionActive
                ? "联机会话开始前读取；此处修改将在下次联机时生效。"
                : "联机会话开始前读取；此处修改会成为本机默认值。",
                rows(CoopOptionsRegistry.Tier.LAUNCH, role, sessionActive, reader)));
        return new CoopOptionsView(sections);
    }

    private static List<Row> rows(CoopOptionsRegistry.Tier tier, CoopConnectionRole role,
                                  boolean sessionActive, Reader reader) {
        List<Row> rows = new ArrayList<>();
        for (CoopOptionsRegistry.Option option : CoopOptionsRegistry.byTier(tier)) {
            if (option.dOnly()) {
                // -D-only keys are not settings and are deliberately not discoverable as such.
                continue;
            }
            rows.add(row(option, role, sessionActive, reader));
        }
        return rows;
    }

    private static Row row(CoopOptionsRegistry.Option option, CoopConnectionRole role,
                           boolean sessionActive, Reader reader) {
        String key = option.key();
        boolean policy = option.tier() == CoopOptionsRegistry.Tier.POLICY;
        boolean guest = role == CoopConnectionRole.GUEST;
        boolean commandLine = reader.commandLine(key);

        String value;
        String tag;
        // A -D only rules the row when it is what supplied the value in force. On a policy key of a
        // campaign that has already been seeded it did not: the stored campaign value wins over the
        // install default from the seeding onwards (CoopOptionsPolicy.ensureSeeded), so tagging that
        // row "(command line)" named the wrong source, and locking it stopped the host editing a
        // campaign rule policy.set would have taken.
        boolean commandLineInForce = commandLine;
        if (policy) {
            String fromPolicy = reader.policyValue(key);
            commandLineInForce = commandLine && fromPolicy == null;
            value = fromPolicy == null ? option.coerce(reader.localValue(key)).value() : fromPolicy;
            tag = guest ? TAG_HOST_SETTING : (fromPolicy == null ? TAG_DEFAULT : TAG_CAMPAIGN);
        } else {
            value = option.coerce(reader.localValue(key)).value();
            tag = reader.userFile(key) ? TAG_LOCAL : TAG_DEFAULT;
        }
        if (commandLineInForce) {
            tag = TAG_COMMAND_LINE;
        }

        boolean editable;
        if (commandLineInForce) {
            editable = false;
        } else if (policy) {
            // Everyone except a guest owns their own campaign's rules - including a client that has
            // not started hosting yet, which is exactly when a host wants to set them.
            editable = !guest;
        } else if (option.tier() == CoopOptionsRegistry.Tier.LAUNCH) {
            editable = !sessionActive;
        } else {
            editable = true;
        }

        Control control = editable ? control(option) : Control.NONE;
        if (control == Control.NONE) {
            editable = false;
        }

        return new Row(key, label(key), option.tier(), valueText(option, value), value, tag,
                editable, control, CONFIRM_REQUIRED.contains(key),
                policy && !CoopOptionsRegistry.PAUSE_ON_GUEST_SCREENS.equals(key) && reader.policyPending(key)
                        ? "等待生效：" + appliesAtText(option.appliesAt()) : "",
                note(option, sessionActive, control), option.description());
    }

    private static Control control(CoopOptionsRegistry.Option option) {
        if(CoopOptionsRegistry.PAUSE_ON_GUEST_SCREENS.equals(option.key()))return Control.NONE;
        if (LAUNCH_READ_POLICY_KEYS.contains(option.key())) {
            // Read-only, and the row's own note says why. These sync and display, but the value in
            // force on each install is that install's launch setting, so a working stepper here
            // would spend a snapshot and a feed line on both clients to move a number nothing reads.
            return Control.NONE;
        }
        switch (option.type()) {
            case BOOL:
                return Control.TOGGLE;
            case ENUM:
                return option.allowedValues().size() > 1 ? Control.CYCLE : Control.NONE;
            case INT: {
                Integer step = STEPS.get(option.key());
                return step != null && step > 0 && option.min() < option.max()
                        ? Control.STEPPER : Control.NONE;
            }
            case STRING:
            default:
                return CoopOptionsRegistry.PASSWORD.equals(option.key()) ? Control.CLEAR : Control.NONE;
        }
    }

    private static String note(CoopOptionsRegistry.Option option, boolean sessionActive,
                               Control control) {
        if(CoopOptionsRegistry.PAUSE_ON_GUEST_SCREENS.equals(option.key()))return NOTE_FIXED_CORE_PAUSE;
        if (INERT_KEYS.contains(option.key())) {
            // 2026-09-14: used to say "<owner> wires it", which promises a specific phase will
            // start reading the key. Three of these owners (Phase 24 x2, Phase 8) already shipped
            // without ever consulting their key - see the option descriptions for what actually
            // happens instead. The suffix no longer promises a future; it states the present fact.
            return "当前版本中暂未生效（该设置尚未接入功能）";
        }
        if (LAUNCH_READ_POLICY_KEYS.contains(option.key())) {
            return "每台电脑在启动时读取自己的设置；此处仅用于让双方查看当前值";
        }
        if (option.tier() == CoopOptionsRegistry.Tier.LAUNCH && sessionActive) {
            return NOTE_NEXT_LAUNCH;
        }
        if (control == Control.NONE && option.type() == CoopOptionsRegistry.Type.STRING) {
            return NOTE_FILE_ONLY;
        }
        if (control == Control.NONE && option.type() == CoopOptionsRegistry.Type.INT
                && !STEPS.containsKey(option.key())) {
            return option.min() == option.max()
                    ? "当前版本固定为 " + option.min() : NOTE_FILE_ONLY;
        }
        return "";
    }

    private static String appliesAtText(String canonical) {
        if (canonical == null || canonical.isEmpty()) {
            return "";
        }
        return switch (canonical) {
            case "next screen open/close" -> "下一次打开或关闭界面时";
            case "next launch" -> "下次启动时";
            case "immediately" -> "立即生效";
            default -> canonical;
        };
    }

    /** The value as a player reads it. */
    public static String valueText(CoopOptionsRegistry.Option option, String value) {
        String raw = value == null ? "" : value;
        if (CoopOptionsRegistry.PASSWORD.equals(option.key())) {
            // Never printed: the intel screen is shareable in a screenshot, and the password is the
            // one value here that a screenshot must not leak.
            return raw.isEmpty() ? "未设置" : "已设置";
        }
        switch (option.type()) {
            case BOOL:
                return Boolean.parseBoolean(raw) ? "开启" : "关闭";
            case INT:
                if (raw.isEmpty()) {
                    return "未设置";
                }
                return CoopOptionsRegistry.RECONNECT_GRACE_SECONDS.equals(option.key())
                        ? raw + " 秒" : raw;
            case ENUM:
            case STRING:
            default:
                return raw.isEmpty() ? "未设置" : valueLabel(option.key(), raw);
        }
    }

    /**
     * Translates canonical option values for display only. Raw values remain unchanged for storage
     * and wire compatibility.
     */
    public static String valueLabel(String key, String value) {
        if (value == null || value.isEmpty()) {
            return "未设置";
        }
        return switch (key == null ? "" : key) {
            case CoopOptionsRegistry.PORT_MAPPING -> switch (value) {
                case "auto" -> "自动";
                case "off" -> "关闭";
                default -> value;
            };
            case CoopOptionsRegistry.LOOT_SPLIT -> switch (value) {
                case "equal" -> "均分";
                default -> value;
            };
            case CoopOptionsRegistry.INCOME_SPLIT -> switch (value) {
                case "equal" -> "均分";
                case "host-banks" -> "归房主所有";
                default -> value;
            };
            case CoopOptionsRegistry.HUD_CORNER -> switch (value) {
                case "TR" -> "右上";
                case "TL" -> "左上";
                case "BR" -> "右下";
                case "BL" -> "左下";
                default -> value;
            };
            case CoopOptionsRegistry.FEED_VERBOSITY -> switch (value) {
                case "all" -> "全部";
                case "important" -> "重要事件";
                case "off" -> "关闭";
                default -> value;
            };
            case CoopOptionsRegistry.PARTNER_COLOR -> switch (value.toLowerCase(java.util.Locale.ROOT)) {
                case "blue" -> "蓝色";
                case "green" -> "绿色";
                case "yellow" -> "黄色";
                case "orange" -> "橙色";
                case "red" -> "红色";
                case "purple" -> "紫色";
                case "white" -> "白色";
                default -> value;
            };
            default -> switch (value.toLowerCase(java.util.Locale.ROOT)) {
                case "auto" -> "自动";
                case "on", "true" -> "开启";
                case "off", "false" -> "关闭";
                case "small" -> "小型";
                case "normal" -> "标准";
                case "young" -> "年轻";
                case "average" -> "普通";
                case "old" -> "古老";
                case "mixed", "any" -> "混合";
                case "none", "unset", "not set" -> "未设置";
                default -> value;
            };
        };
    }

    /**
     * What a button press produces, or null when the press does nothing.
     *
     * @param direction {@code +1} for the toggle/cycle/plus press, {@code -1} for the stepper's
     *                  minus. Ignored by {@link Control#CLEAR}.
     */
    public static String nextValue(String key, String current, int direction) {
        CoopOptionsRegistry.Option option = CoopOptionsRegistry.require(key);
        String raw = current == null ? "" : current;
        switch (option.type()) {
            case BOOL:
                return Boolean.parseBoolean(raw) ? "false" : "true";
            case ENUM: {
                List<String> allowed = option.allowedValues();
                if (allowed.size() < 2) {
                    return null;
                }
                int index = allowed.indexOf(option.coerce(raw).value());
                int step = direction < 0 ? -1 : 1;
                int next = ((index + step) % allowed.size() + allowed.size()) % allowed.size();
                return allowed.get(next);
            }
            case INT: {
                Integer step = STEPS.get(key);
                if (step == null || step <= 0) {
                    return null;
                }
                int value;
                try {
                    value = Integer.parseInt(option.coerce(raw).value());
                } catch (NumberFormatException ex) {
                    value = option.min();
                }
                int moved = value + (direction < 0 ? -step : step);
                int clamped = Math.max(option.min(), Math.min(option.max(), moved));
                return clamped == value ? null : String.valueOf(clamped);
            }
            case STRING:
            default:
                return CoopOptionsRegistry.PASSWORD.equals(key) ? "" : null;
        }
    }

    /**
     * The confirm-dialog text for a row, or "" when the row needs no confirmation.
     *
     * <p>Each one names the trade-off rather than asking "are you sure": a dialog that only says
     * "are you sure" is a dialog the player learns to click through.
     */
    public static String confirmPrompt(String key, String current) {
        if (CoopOptionsRegistry.PASSWORD.equals(key)) {
            return "清除联机密码？\n\n任何能够连接到房主端口的玩家都可能加入。再次创建联机前，可在 saves/common/coop_options.json.data 中设置新密码，或使用 -Dcoop.password=... 启动参数。";
        }
        // coop.reconnectGraceSeconds used to have a prompt here. It no longer has a control (see
        // LAUNCH_READ_POLICY_KEYS in control()), so there is nothing left to confirm.
        return "";
    }

    /**
     * The keys "Reset to defaults" drops from {@code saves/common/coop_options.json.data}.
     *
     * <p>{@link CoopOptionsRegistry.Tier#CLIENT} only. The launch tier - host port, join address,
     * join port, router port mapping, password, display name - is deliberately left alone: it is how
     * this install reaches its partner, it took typing into a file to set, and a player who presses
     * a button labelled "reset to defaults" on a page of gameplay preferences is not asking to be
     * disconnected the next time they launch. The policy tier is reset separately, on the campaign,
     * and only by the client that owns it.
     */
    public static List<String> resetKeys() {
        List<String> keys = new ArrayList<>();
        for (CoopOptionsRegistry.Option option
                : CoopOptionsRegistry.byTier(CoopOptionsRegistry.Tier.CLIENT)) {
            if (!option.dOnly()) {
                keys.add(option.key());
            }
        }
        return List.copyOf(keys);
    }

    /**
     * The confirm text for the Reset button.
     *
     * <p>Names what moves and what does not, because the button's own label ("Reset to defaults")
     * reads as "everything on this page" and that is not what it does.
     */
    public static String resetPrompt(boolean guest) {
        String local = "个人偏好（" + labelList(resetKeys())
                + "）将恢复为模组默认值。连接设置（" + labelList(launchKeys())
                + "）不会更改，启动参数中设置的值也不会更改。";
        return guest
                ? "将个人偏好恢复为默认值？\n\n" + local
                        + "\n\n房主负责管理的战役规则不会更改。"
                : "将当前战役规则和个人偏好恢复为默认值？\n\n本页第一部分中的战役规则将恢复为默认值。\n\n" + local;
    }

    private static List<String> launchKeys() {
        List<String> keys = new ArrayList<>();
        for (CoopOptionsRegistry.Option option
                : CoopOptionsRegistry.byTier(CoopOptionsRegistry.Tier.LAUNCH)) {
            if (!option.dOnly()) {
                keys.add(option.key());
            }
        }
        return keys;
    }

    private static String labelList(List<String> keys) {
        StringBuilder text = new StringBuilder();
        for (String key : keys) {
            if (text.length() > 0) {
                text.append(", ");
            }
            text.append(label(key).toLowerCase(java.util.Locale.ROOT));
        }
        return text.toString();
    }

    /**
     * The feed line for a policy reset. One line for the whole sweep, and the same wording on both
     * sides: a reset moves several keys at once, so naming them would be a paragraph, and the host
     * reading "the host reset..." is clearer than a first-person line that does not say who.
     */
    public static final String RESET_LINE = "联机：房主重置了战役规则。";

    /**
     * The feed line for a policy change, on both sides of the link.
     *
     * @param local true on the client that made the change; false on the one that was told about it
     */
    public static String changeLine(String key, String value, boolean local) {
        CoopOptionsRegistry.Option option = CoopOptionsRegistry.option(key);
        String text = option == null ? String.valueOf(value) : valueText(option, value);
        return local
                ? "联机：" + label(key) + "已设置为" + text + "。"
                : "联机：房主将" + label(key) + "设置为" + text + "。";
    }
}
