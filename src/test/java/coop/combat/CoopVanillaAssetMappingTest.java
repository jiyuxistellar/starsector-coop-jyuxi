package coop.combat;

import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** Regression checks against the static asset audit made from the user's exact Starsector 0.98a-RC8 files. */
class CoopVanillaAssetMappingTest {
    private static final String ROOT = "/coop/combat/vanilla-0.98a-RC8/";

    @Test
    void allVanillaHullIdsHaveResolvedSprites() throws IOException {
        Table table = read("hulls.csv");
        assertEquals(203, table.rows().size());
        Set<String> ids = new HashSet<>();
        for (Map<String, String> row : table.rows()) {
            // Multiple definitions can intentionally reuse module hull IDs; count definitions and
            // require every listed hull sprite to resolve instead of assuming IDs are globally unique.
            ids.add(row.get("hull_id"));
            assertEquals("YES", row.get("asset_resolved"), row.get("hull_id"));
            assertFalse(row.get("sprite_path").isBlank(), row.get("hull_id"));
            assertTrue(Float.parseFloat(row.get("collision_radius")) >= 0f, row.get("hull_id"));
        }
        assertTrue(ids.size() > 150, "the catalog should contain substantial distinct hull coverage");
    }

    @Test
    void projectileCatalogDistinguishesSpriteEntitiesFromSpecialEffects() throws IOException {
        Table table = read("projectiles.csv");
        assertEquals(105, table.rows().size());
        int missiles = 0, projectiles = 0, resolved = 0, specialWithoutSprite = 0;
        Map<String, Map<String, String>> byId = new HashMap<>();
        for (Map<String, String> row : table.rows()) {
            assertFalse(row.get("spec_id").isBlank());
            assertNull(byId.put(row.get("spec_id"), row), "duplicate projectile spec ID: " + row.get("spec_id"));
            if ("missile".equals(row.get("spec_class"))) missiles++;
            else if ("projectile".equals(row.get("spec_class"))) projectiles++;
            if ("YES".equals(row.get("asset_resolved"))) {
                resolved++;
                assertFalse(row.get("sprite_path").isBlank(), row.get("spec_id"));
                assertTrue(Long.parseLong(row.get("sprite_size_bytes")) > 0, row.get("spec_id"));
            } else {
                assertEquals("NONE", row.get("asset_resolved"), row.get("spec_id"));
                assertTrue(row.get("sprite_path").isBlank(), row.get("spec_id"));
                specialWithoutSprite++;
            }
        }
        assertEquals(49, missiles);
        assertEquals(56, projectiles);
        assertEquals(84, resolved);
        assertEquals(21, specialWithoutSprite);
    }

    @Test
    void everyAuditedWeaponReferenceResolvesBySpecIdAndHonorsSpriteAvailability() throws IOException {
        Table projectiles = read("projectiles.csv");
        Map<String, Map<String, String>> projectileById = new HashMap<>();
        for (Map<String, String> projectile : projectiles.rows()) projectileById.put(projectile.get("spec_id"), projectile);

        Table weapons = read("weapons.csv");
        assertEquals(120, weapons.rows().size());
        Set<String> weaponIds = new HashSet<>();
        int spriteReady = 0, specialWithoutSprite = 0;
        for (Map<String, String> weapon : weapons.rows()) {
            assertTrue(weaponIds.add(weapon.get("weapon_id")), "duplicate weapon ID: " + weapon.get("weapon_id"));
            String specId = weapon.get("projectile_spec_id");
            Map<String, String> projectile = projectileById.get(specId);
            assertNotNull(projectile, "unresolved projectileSpecId " + specId + " from " + weapon.get("weapon_id"));
            if ("YES".equals(weapon.get("sprite_status"))) {
                spriteReady++;
                assertEquals("YES", projectile.get("asset_resolved"), specId);
                assertEquals(projectile.get("sprite_path"), weapon.get("sprite_path"), specId);
                assertFalse(weapon.get("sprite_path").isBlank(), specId);
            } else {
                specialWithoutSprite++;
                assertEquals("NONE", weapon.get("sprite_status"), weapon.get("weapon_id"));
                assertTrue(weapon.get("sprite_path").isBlank(), weapon.get("weapon_id"));
            }
        }
        assertEquals(98, spriteReady);
        assertEquals(22, specialWithoutSprite);
    }

    private static Table read(String fileName) throws IOException {
        String path = ROOT + fileName;
        try (InputStream stream = CoopVanillaAssetMappingTest.class.getResourceAsStream(path)) {
            assertNotNull(stream, "missing regression asset table: " + path);
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                String headerLine = reader.readLine();
                assertNotNull(headerLine, "empty asset table: " + path);
                List<String> headers = parseCsvLine(stripBom(headerLine));
                List<Map<String, String>> rows = new ArrayList<>();
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.isBlank()) continue;
                    List<String> fields = parseCsvLine(line);
                    assertEquals(headers.size(), fields.size(), "malformed CSV row in " + path + ": " + line);
                    Map<String, String> row = new HashMap<>();
                    for (int i = 0; i < headers.size(); i++) row.put(headers.get(i), fields.get(i));
                    rows.add(row);
                }
                return new Table(rows);
            }
        }
    }

    private static String stripBom(String value) {
        return value != null && !value.isEmpty() && value.charAt(0) == '\uFEFF' ? value.substring(1) : value;
    }

    private static List<String> parseCsvLine(String line) {
        List<String> fields = new ArrayList<>();
        StringBuilder field = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '"') {
                if (quoted && i + 1 < line.length() && line.charAt(i + 1) == '"') {
                    field.append('"'); i++;
                } else {
                    quoted = !quoted;
                }
            } else if (c == ',' && !quoted) {
                fields.add(field.toString()); field.setLength(0);
            } else {
                field.append(c);
            }
        }
        if (quoted) throw new IllegalArgumentException("unterminated CSV quote: " + line);
        fields.add(field.toString());
        return fields;
    }

    private record Table(List<Map<String, String>> rows) { }
}
