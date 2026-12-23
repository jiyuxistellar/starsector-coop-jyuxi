package coop.campaign;

import com.fs.starfarer.api.campaign.rules.CommandPlugin;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Guards the shipped {@code data/campaign/rules.csv}, which nothing else can check: the engine reads
 * it at data-load time, ten seconds before any mod code runs, and a mistake in it either throws
 * during loading or - worse - silently drops a row.
 *
 * <p>Two things are asserted. First the file's own invariants, which the header comment spells out
 * and which the engine enforces with a {@code RuntimeException}: seven columns per row, and no id
 * used twice. Duplicate ids are the trap worth a test, because our comment rows are <em>quoted</em>
 * and so survive the CSV parser and occupy an id - two identical comment lines anywhere in the file
 * are a hard load failure that no amount of reading the diff makes obvious.
 *
 * <p>Then the Galatia Academy gate: every root entry into the story chain has to be present as a
 * replacement row carrying {@link CoopStoryChainGate#GUEST_RULE_CONDITION}, with the vanilla
 * conditions it was copied from still in place, so the row is unreachable on a guest and byte-for-byte
 * vanilla on the host. A sample of each row's vanilla conditions is listed here rather than the whole
 * set: enough that dropping one while transcribing is caught, without pinning prose the next game
 * version may reword.
 */
class CoopRulesFileTest {

    private static final Path INSTALL = Path.of(System.getProperty("coop.test.install", "."));
    private static final Path RULES = INSTALL.resolve("data/campaign/rules.csv");
    private static final Pattern COOP_COMMAND = Pattern.compile("^\\s*!?(Coop\\w+)(?:\\s|$)");

    @Test
    void scavengerChartQuoteAndConfirmationUseTheSameGuestCommand() throws IOException {
        var entry = rows().stream().filter(row -> row.get(0).startsWith("coopScavengerChart"))
                .collect(java.util.stream.Collectors.toMap(row -> row.get(0), row -> row));
        assertTrue(entry.get("coopScavengerChartOffer").get(2).contains("$menuState == fleetConvMain"));
        assertTrue(entry.get("coopScavengerChartOffer").get(5).contains("coopScavengerChartQuote"));
        assertEquals("CoopScavengerChartGuard quote", entry.get("coopScavengerChartQuote").get(3));
        var confirm = entry.get("coopScavengerChartPurchase");
        assertTrue(confirm.get(2).contains("CoopScavengerChartGuard confirm $option"));
        assertTrue(confirm.get(3).contains("CoopScavengerChartGuard buy $option"));
        assertFalse(confirm.get(3).contains("AddCredits"));
    }

    @Test
    void guestKnightCommissionRoutesBothOriginalAcceptancesThroughTheGileadContact() throws IOException {
        var rules = rows().stream().filter(row -> row.get(0).startsWith("coopGuestJaspis") || row.get(0).equals("coopGuestGileadAudience"))
                .collect(java.util.stream.Collectors.toMap(row -> row.get(0), row -> row));
        assertTrue(rules.get("coopGuestGileadAudience").get(3).contains("shrineDoLeavePostEnd"));
        for (var pair : Map.of("coopGuestJaspisAudience", "lpp_jaspisWrapUp5", "coopGuestJaspisCommission", "lke_jaspisStartEnd1",
                "coopGuestJaspisCommissionTry", "lke_jaspisStartEnd1b").entrySet()) {
            var row = rules.get(pair.getKey());
            assertTrue(row.get(2).contains("$option == " + pair.getValue() + " "));
            assertTrue(row.get(2).contains("$market.id == gilead"));
            assertTrue(row.get(2).contains("$global.coopIsGuest"));
            assertTrue(row.get(3).lines().findFirst().orElseThrow().equals("CoopKnightLead"));
            assertFalse(row.get(3).contains("AddCredits"));
        }
    }

    @Test
    void guestVolturnAcceptanceIsAttachedToTheNativeAsharuBarOffer() throws IOException {
        var row = rows().stream().filter(entry -> entry.get(0).equals("coopGuestAsharuPassage")).findFirst().orElseThrow();
        assertTrue(row.get(2).contains("$option == anh_cantinaAccept"));
        assertTrue(row.get(2).contains("$market.id == asharu"));
        assertTrue(row.get(2).contains("$global.coopIsGuest"));
        assertEquals("CoopVolturnPassageLead", row.get(3).lines().findFirst().orElseThrow());
        assertFalse(row.get(3).contains("AcceptMission"));
    }

    @Test
    void theEngineKeepsTheSelectedOptionUntilTheGuestReceiptsHaveReadIt() throws IOException {
        // FireBest clears and inserts CSV options before running any of the script commands.
        var entryPoints = Set.of("coopGuestPilgrimageLead", "coopGuestJaspisAudience", "coopGuestJaspisCommission",
                "coopGuestJaspisCommissionTry", "coopGuestAsharuPassage", "coopGuestUsurpersOpening");
        var found = rows().stream().filter(row -> entryPoints.contains(row.get(0))).toList();
        assertEquals(entryPoints.size(), found.size());
        for (var row : found) assertTrue(row.get(5).isBlank(), row.get(0));
    }

    @Test
    void academyKantaNegotiationIncludesTheOriginalPortAndTheEpiphanyBar() throws IOException {
        var routes = rows().stream().filter(row -> row.get(0).startsWith("coopAcademyKanta"))
                .collect(java.util.stream.Collectors.toMap(row -> row.get(0), row -> row));
        assertTrue(routes.get("coopAcademyKantaDen").get(2).contains("$id == kantas_den"));
        var cotton = routes.get("coopAcademyKantaCotton");
        assertEquals("AddBarEvents", cotton.get(1));
        assertTrue(cotton.get(2).contains("$market.id == epiphany"));
        assertTrue(cotton.get(3).contains("coopKantaTeaRoom"));
        assertEquals("CoopAcademyKantaRoute tea", routes.get("coopAcademyKantaTeaRoom").get(3));
        assertTrue(routes.get("coopAcademyKantaReserved").get(2).contains("!$global.coopIsGuest"));
    }

    @Test
    void hamatsuAudienceUsesTheDenAndTheStationKingGuestConversation() throws IOException {
        var routes = rows().stream().filter(row -> row.get(0).startsWith("coopHamatsuKanta"))
                .collect(java.util.stream.Collectors.toMap(row -> row.get(0), row -> row));
        var king = routes.get("coopHamatsuKantaStationKing");
        assertEquals("KDStationKingOptions", king.get(1));
        assertEquals(List.of("$market.id == kantas_den", "$global.coopIsGuest"), king.get(2).lines().toList());
        var den = routes.get("coopHamatsuKantaDen");
        assertEquals("PopulateOptions", den.get(1));
        assertTrue(den.get(2).contains("$id == kantas_den"));
        var choice = routes.get("coopHamatsuKantaChoice");
        assertTrue(choice.get(2).contains("$global.coopIsGuest"));
        assertEquals("CoopHamatsuKanta select", choice.get(3));
    }

    /** Every academy root entry, mapped to vanilla conditions that must have survived the copy. */
    private static final Map<String, List<String>> ACADEMY_GATE = academyGate();

    /**
     * The two commission entries, same shape. They are the only {@code PopulateOptions} rows in
     * vanilla that offer {@code cmsn_askCommission} / {@code cmsn_resignCommission}, so replacing
     * them removes the whole branch on a guest; every other {@code cmsn_*} row is a
     * {@code DialogOptionSelected} on an option that is never shown.
     */
    private static Map<String, List<String>> academyGate() {
        Map<String, List<String>> gate = new LinkedHashMap<>();
        gate.put("gaDHOhookStart",
                List.of("!$global.gaDHO_didInvite", "$global.daysSinceStart > 365", "RollProbability 0.3"));
        gate.put("gaDHOhookStartDev",
                List.of("!$global.gaDHO_didInvite", "$global.isDevMode"));
        gate.put("gaDHOjustFoundArrayStart",
                List.of("$oneslaughtSensorArray score:100", "!$global.gaDHO_inProgress"));
        gate.put("hamatsu_PostShipRecoverySpecial",
                List.of("$srs_memberId == hamatsu score:1000"));
        gate.put("gaDevMenuOption",
                List.of("$id == station_galatia_academy", "$global.isDevMode"));
        return gate;
    }

    @Test
    void academyMenuOffersTheStockFirstVisitAndRoutesTheGuestChoiceToTheRoom() throws IOException {
        var original = rows().stream().filter(row -> "gaAddOptionMeetProvost".equals(row.get(0))).findFirst().orElseThrow();
        assertEquals(List.of("$id == station_galatia_academy", "!$player.metBaird"), original.get(2).lines().toList());
        var route = rows().stream().filter(row -> "coopAcademyContactChoice".equals(row.get(0))).findFirst().orElseThrow();
        assertEquals("DialogOptionSelected", route.get(1));
        assertTrue(route.get(2).contains("$global.coopIsGuest"));
        assertEquals("CoopAcademyContactMenu select", route.get(3));
        var research = rows().stream().filter(row -> "coopAcademyResearchAtContact".equals(row.get(0))).findFirst().orElseThrow();
        assertTrue(research.get(2).contains("$option == mh_open"));
        assertTrue(research.get(2).contains("$id == sebestyen"));
        assertEquals("CoopAcademyContactMenu research", research.get(3));
        var baird = rows().stream().filter(row -> "coopAcademyBairdMessage".equals(row.get(0))).findFirst().orElseThrow();
        assertTrue(baird.get(2).contains("$global.asebSayBairdWantsToTalk"));
        assertEquals("CoopAcademyContactMenu bairdMessage", baird.get(3));
        var shuttle = rows().stream().filter(row -> "coopAcademyGuestBairdShuttle".equals(row.get(0))).findFirst().orElseThrow();
        assertTrue(shuttle.get(2).contains("$option == gaBairdShuttle"));
        assertEquals("CoopAcademyContactMenu bairdShuttle", shuttle.get(3));
        var tavern = rows().stream().filter(row -> "goToTheGABarEventOption".equals(row.get(0))).findFirst().orElseThrow();
        assertTrue(tavern.get(2).contains("$global.daysSinceStart > 180"));
        assertTrue(tavern.get(2).contains("RollProbability 0.2"));
        assertFalse(tavern.get(2).contains(CoopStoryChainGate.GUEST_RULE_CONDITION));
        var survey = rows().stream().filter(row -> "gaIntro2surveyOpen".equals(row.get(0))).findFirst().orElseThrow();
        assertTrue(survey.get(2).contains("$option == surveyPerform"));
        assertTrue(survey.get(2).contains("RollProbability 0.3 score:1000"));
        assertFalse(survey.get(2).contains(CoopStoryChainGate.GUEST_RULE_CONDITION));
    }

    @Test
    void temporaryMagecTransitStartsFromTheScannedQuestGateDialog() throws IOException {
        var rules = rows();
        var open = rules.stream().filter(row -> "coopAcademyMagecGate".equals(row.get(0))).findFirst().orElseThrow();
        assertEquals("OpenInteractionDialog", open.get(1));
        assertTrue(open.get(2).contains("$tag:gate\n$global.coopIsGuest\nCoopAcademyMagecGate available"));
        assertTrue(open.get(5).contains("coopAcademyMagecTransit:"));
        var choose = rules.stream().filter(row -> "coopAcademyMagecTransit".equals(row.get(0))).findFirst().orElseThrow();
        assertEquals("DialogOptionSelected", choose.get(1));
        assertTrue(choose.get(2).contains("$global.coopIsGuest"));
        assertEquals("CoopAcademyMagecGate select", choose.get(3));
    }

    @Test
    void theNativeJanusConclusionUsesTheReservedChoice() throws IOException {
        var rule = rows().stream().filter(row -> "coopCareerJanusChoiceGuard".equals(row.get(0))).findFirst().orElseThrow();
        assertEquals("DialogOptionSelected", rule.get(1));
        assertTrue(rule.get(2).contains("$option == gaATG_conclusion"));
        assertEquals("CoopCareerJanusGuard relay", rule.get(3));
    }

    @Test
    void everyRowHasTheSevenColumnsTheLoaderExpects() throws IOException {
        List<List<String>> rows = rows();

        assertEquals(List.of("id", "trigger", "conditions", "script", "text", "options", "notes"),
                rows.get(0), "header");
        for (List<String> row : rows) {
            assertEquals(7, row.size(), "wrong column count in row starting " + row.get(0));
        }
    }

    @Test
    void everyCoopRuleCommandCanBeInstantiatedFromTheRegisteredPackages() throws Exception {
        var settings = new JSONObject(Files.readString(INSTALL.resolve("data/config/settings.json")));
        var additional = settings.optJSONArray("ruleCommandPackages");
        var packages = new ArrayList<>(List.of(
                "com.fs.starfarer.api.impl.campaign.rulecmd",
                "com.fs.starfarer.api.impl.campaign.rulecmd.salvage",
                "com.fs.starfarer.api.impl.campaign.rulecmd.newgame",
                "com.fs.starfarer.api.impl.campaign.rulecmd.missions",
                "com.fs.starfarer.api.impl.campaign.rulecmd.academy"));
        if (additional != null) {
            for (int index = 0; index < additional.length(); index++) packages.add(additional.getString(index));
        }

        var references = new LinkedHashMap<String, String>();
        for (var row : rows()) {
            for (var column : row.subList(2, 4)) {
                for (var line : column.lines().toList()) {
                    var command = COOP_COMMAND.matcher(line);
                    if (command.find()) references.putIfAbsent(command.group(1), row.get(0));
                }
            }
        }

        assertTrue(references.size() > 1, "the shipped rules must reference Coop commands");
        for (var reference : references.entrySet()) {
            var matches = new ArrayList<Class<? extends CommandPlugin>>();
            for (var prefix : packages) {
                try {
                    matches.add(Class.forName(prefix + "." + reference.getKey()).asSubclass(CommandPlugin.class));
                } catch (ClassNotFoundException ignored) {
                    // RC8 also proceeds to the next package for an absent command.
                }
            }
            assertEquals(1, matches.size(), reference.getValue() + " references " + reference.getKey());
            matches.get(0).getConstructor().newInstance();
        }
    }

    @Test
    void eventideReadbackWatchesTheNativeMarketReturnWithoutReplacingItsEffects() throws IOException {
        var readback = rows().stream().filter(row -> row.get(0).equals("coopEventideDuelReadback")).findFirst().orElseThrow();
        assertEquals("MarketPostOpen", readback.get(1));
        assertTrue(readback.get(2).contains("$market.id == eventide"));
        assertTrue(readback.get(2).contains("CoopSideStoryChoiceGuard COOP_EVENTIDE_MARKET_RETURN"));
        assertEquals(List.of("", "", "", ""), readback.subList(3, 7));
        assertTrue(rows().stream().noneMatch(row -> row.get(0).equals("soeFightWinPrevail") || row.get(0).equals("soeFightLoseLeave")));
    }

    @Test
    void noIdIsUsedTwice() throws IOException {
        Set<String> seen = new LinkedHashSet<>();
        List<String> duplicates = new ArrayList<>();
        for (List<String> row : rows()) {
            String id = row.get(0);
            if (id.isEmpty()) {
                // An all-empty row is dropped by the loader; that is what our spacer lines are.
                continue;
            }
            if (!seen.add(id)) {
                duplicates.add(id);
            }
        }
        assertEquals(List.of(), duplicates,
                "duplicate ids are a RuntimeException at data load; quoted comment rows count as ids");
    }

    @Test
    void everyAcademyRootEntryIsGatedOnTheGuestFlag() throws IOException {
        assertGated(ACADEMY_GATE);
    }

    /**
     * Red-team P1-5. The commission mirror's whole model is "the host signs, the guest reads one
     * memory key"; nothing enforced it, so a guest could dock at any faction market and take a
     * commission through vanilla, giving it a private salary, private bounties, and an
     * {@code $fcm_faction} its own intel would later clear out from under the mirrored value.
     */
    @Test
    void bothCommissionOptionsAreGatedOnTheGuestFlag() throws IOException {
        var all=rows();
        for(String option:List.of("cmsn_askCommission","cmsn_accept","cmsn_resignCommission","cmsn_resignConfirm")) {
            assertTrue(all.stream().anyMatch(r->r.get(0).startsWith("coopGuestCommission")
                    && r.get(1).equals("DialogOptionSelected") && r.get(2).contains("$option == "+option)
                    && r.get(2).contains("$global.coopIsGuest score:1000000")));
        }
        assertTrue(all.stream().noneMatch(r->r.get(0).equals("cmsn_askForCommissionOpt")||r.get(0).equals("cmsn_resignCommissionOpt")),
                "Nex native commission rules must not be overridden by Coop");
    }

    @Test
    void theGatedOptionIdsTheLogNamesAreTheOnesTheCsvActuallyWithholds() throws IOException {
        Map<String, String> optionsById = new LinkedHashMap<>();
        for (List<String> row : rows()) {
            optionsById.put(row.get(0), row.get(5));
        }
        for (String optionId : CoopStoryChainGate.GUEST_GATED_OPTIONS) {
            assertTrue(rows().stream().anyMatch(r->r.get(2).contains("$option == "+optionId)),
                    "each hidden commission option also needs a selection-time guard");
        }
    }

    private static void assertGated(Map<String, List<String>> gate) throws IOException {
        Map<String, String> conditionsById = new LinkedHashMap<>();
        for (List<String> row : rows()) {
            conditionsById.put(row.get(0), row.get(2));
        }

        for (Map.Entry<String, List<String>> entry : gate.entrySet()) {
            String id = entry.getKey();
            String conditions = conditionsById.get(id);
            assertNotNull(conditions, "no row replaces vanilla rule " + id);
            assertTrue(conditions.lines().map(String::trim)
                            .anyMatch(CoopStoryChainGate.GUEST_RULE_CONDITION::equals),
                    id + " is not gated on " + CoopStoryChainGate.GUEST_RULE_CONDITION);
            for (String vanilla : entry.getValue()) {
                assertTrue(conditions.lines().map(String::trim).anyMatch(vanilla::equals),
                        id + " lost the vanilla condition '" + vanilla + "', so the host path changed");
            }
        }
    }

    @Test
    void theGuestConditionIsSpeltTheWayTheFlagIsPublished() {
        // The rules engine reads sector memory under $global, and the leading $ is part of the key.
        assertEquals("!$global." + CoopStoryChainGate.GUEST_MEMORY_FLAG.substring(1),
                CoopStoryChainGate.GUEST_RULE_CONDITION);
    }

    /**
     * The mod's rules.csv, parsed. Quoted fields may span lines and may contain commas and doubled
     * quotes, so this is a real CSV reader rather than a split on commas.
     */
    private static List<List<String>> rows() throws IOException {
        String text = Files.readString(RULES, StandardCharsets.UTF_8);
        List<List<String>> rows = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder field = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quoted) {
                if (c == '"') {
                    if (i + 1 < text.length() && text.charAt(i + 1) == '"') {
                        field.append('"');
                        i++;
                    } else {
                        quoted = false;
                    }
                } else {
                    field.append(c);
                }
            } else if (c == '"') {
                quoted = true;
            } else if (c == ',') {
                row.add(field.toString());
                field.setLength(0);
            } else if (c == '\n') {
                // RC8's CSV input ignores physically blank lines between rule groups.
                if (row.isEmpty() && field.length() == 0) continue;
                row.add(field.toString());
                field.setLength(0);
                rows.add(row);
                row = new ArrayList<>();
            } else if (c != '\r') {
                field.append(c);
            }
        }
        if (field.length() > 0 || !row.isEmpty()) {
            row.add(field.toString());
            rows.add(row);
        }
        return rows;
    }
}
