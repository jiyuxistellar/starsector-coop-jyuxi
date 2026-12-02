package coop.rewards;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.impl.campaign.procgen.DropGroupRow;
import com.fs.starfarer.api.impl.campaign.procgen.SalvageEntityGenDataSpec.DropData;

import java.util.ArrayList;
import java.util.List;

import static coop.rewards.CoopRewardJson.ArrayValue;
import static coop.rewards.CoopRewardJson.ObjectValue;

/** Exact stock drop inputs for the original fleet, in the same order as the native lists. */
record CoopStockFleetDropTables(List<Drop> random, List<Drop> value) {
    private static final int MAX_ROWS = 64;

    record WeightedRow(String commodity, float frequency, float weight) {
        WeightedRow {
            if (commodity == null || commodity.isBlank() || commodity.length() > 400
                    || commodity.chars().anyMatch(Character::isISOControl)
                    || !Float.isFinite(frequency) || frequency < 0 || frequency > 1_000_000
                    || !Float.isFinite(weight) || weight < 0 || weight > 1_000_000)
                throw new IllegalArgumentException("unrepresentable generated stock drop row");
        }

        ObjectValue encode() {
            return new ObjectValue().put("item", commodity).put("frequency", Float.toHexString(frequency))
                    .put("weight", Float.toHexString(weight));
        }

        static WeightedRow decode(ObjectValue row) {
            return new WeightedRow(row.getString("item"), Float.parseFloat(row.getString("frequency")),
                    Float.parseFloat(row.getString("weight")));
        }
    }

    record Drop(String group, int chances, int maxChances, int value, float valueMult, List<WeightedRow> custom) {
        Drop {
            if (group == null && custom == null || group != null && !group.matches("[a-zA-Z0-9_./:-]{1,120}")
                    || chances < -1 || chances > 10_000
                    || maxChances < -1 || maxChances > 10_000 || value < -1 || value > 100_000_000
                    || !Float.isFinite(valueMult) || valueMult < 0 || valueMult > 1000)
                throw new IllegalArgumentException("unrepresentable stock loot table");
            if (custom != null) {
                if (custom.size() > MAX_ROWS) throw new IllegalArgumentException("generated stock loot table size");
                custom = List.copyOf(custom);
            }
        }

        static Drop capture(DropData data) {
            if (data == null || data.getClass() != DropData.class) throw new IllegalArgumentException("not a stock loot table");
            var picker = data.getCustom();
            List<WeightedRow> custom = null;
            if (picker != null) {
                var items = picker.getItems();
                if (items.size() > MAX_ROWS) throw new IllegalArgumentException("generated stock loot table size");
                custom = new ArrayList<>();
                for (int i = 0; i < items.size(); i++) {
                    var item = items.get(i);
                    if (item == null || item.getClass() != DropGroupRow.class || !"custom".equals(item.getGroup()))
                        throw new IllegalArgumentException("unsupported drop picker implementation");
                    var parsed = new DropGroupRow(item.getCommodity(), "custom", item.getFreq());
                    if (parsed.isMultiValued() != item.isMultiValued())
                        throw new IllegalArgumentException("modified stock drop row");
                    custom.add(new WeightedRow(item.getCommodity(), item.getFreq(), picker.getWeight(i)));
                }
            }
            return new Drop(data.group, data.chances, data.maxChances, data.value, data.valueMult, custom);
        }

        DropData nativeInput() {
            var data = new DropData();
            data.group = group;
            data.chances = chances;
            data.maxChances = maxChances;
            data.value = value;
            data.valueMult = valueMult;
            if (custom != null) {
                data.initCustom();
                var picker = data.getCustom();
                for (var row : custom) {
                    picker.add(new DropGroupRow(row.commodity(), "custom", row.frequency()),
                            row.weight() == 0 ? Float.MIN_NORMAL : row.weight());
                    if (row.weight() == 0) picker.setWeight(picker.getItems().size() - 1, 0);
                }
            }
            return data;
        }

        ObjectValue encode() {
            var encoded = new ObjectValue().put("group", group == null ? "" : group).put("chances", chances)
                    .put("cap", maxChances).put("value", value).put("mult", Float.toHexString(valueMult));
            if (custom != null) encoded.put("custom", new ArrayValue(custom.stream().map(WeightedRow::encode).toList()));
            return encoded;
        }

        static Drop decode(ObjectValue encoded) {
            String group = encoded.getString("group");
            List<WeightedRow> custom = null;
            if (encoded.has("custom")) {
                var rows = encoded.getJSONArray("custom");
                if (rows.length() > MAX_ROWS) throw new IllegalArgumentException("generated stock loot table size");
                custom = new ArrayList<>();
                for (int i = 0; i < rows.length(); i++) custom.add(WeightedRow.decode(rows.getJSONObject(i)));
            }
            return new Drop(group.isEmpty() ? null : group, encoded.getInt("chances"), encoded.getInt("cap"),
                    encoded.getInt("value"), Float.parseFloat(encoded.getString("mult")), custom);
        }
    }

    CoopStockFleetDropTables {
        random = List.copyOf(random);
        value = List.copyOf(value);
        if (random.size() + value.size() > MAX_ROWS) throw new IllegalArgumentException("stock loot table size");
    }

    static CoopStockFleetDropTables capture(CampaignFleetAPI fleet) {
        var random = fleet.getDropRandom();
        var value = fleet.getDropValue();
        if (random == null || value == null || random.size() + value.size() > MAX_ROWS)
            throw new IllegalArgumentException("unavailable original stock loot tables");
        return new CoopStockFleetDropTables(random.stream().map(Drop::capture).toList(), value.stream().map(Drop::capture).toList());
    }

    boolean empty() { return random.isEmpty() && value.isEmpty(); }

    String encode() {
        String result = new ObjectValue().put("random", new ArrayValue(random.stream().map(Drop::encode).toList()))
                .put("value", new ArrayValue(value.stream().map(Drop::encode).toList())).toString();
        if (coop.net.CoopMessages.utf8Length(result) > 20_000) throw new IllegalArgumentException("stock loot table wire size");
        return result;
    }

    static CoopStockFleetDropTables decode(String raw) {
        if (raw.length() > 20_000) throw new IllegalArgumentException("stock loot table wire size");
        var row = new ObjectValue(raw);
        return new CoopStockFleetDropTables(read(row.getJSONArray("random")), read(row.getJSONArray("value")));
    }

    private static List<Drop> read(ArrayValue values) {
        if (values.length() > MAX_ROWS) throw new IllegalArgumentException("stock loot table size");
        var result = new ArrayList<Drop>();
        for (int i = 0; i < values.length(); i++) result.add(Drop.decode(values.getJSONObject(i)));
        return result;
    }
}
