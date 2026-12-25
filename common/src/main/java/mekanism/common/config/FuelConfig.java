package mekanism.common.config;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import mekanism.api.datamaps.chemical.attribute.ChemicalFuel;
import mekanism.common.config.value.CachedConfigValue;
import net.minecraft.resources.Identifier;
import net.neoforged.neoforge.common.ModConfigSpec;
import org.jspecify.annotations.Nullable;

/**
 * Lets modpacks set the fuel values of chemicals (Gas-Burning Generator fuels, and the hydrogen energy density the Electrolytic Separator and Gas-Burning
 * Generator buffer derive from) in a config file instead of a datapack. Entries here replace the values of the {@code mekanism:chemical_attribute_fuel}
 * data map; chemicals that are not listed keep their data map value.
 */
public class FuelConfig extends BaseMekanismConfig {

    private final ModConfigSpec configSpec;

    public final CachedConfigValue<List<? extends String>> fuels;

    @Nullable
    private List<? extends String> parsedFrom;
    private Map<Identifier, ChemicalFuel> overrides = Map.of();

    FuelConfig() {
        ModConfigSpec.Builder builder = new ModConfigSpec.Builder();
        fuels = CachedConfigValue.wrap(this, builder
              .comment("Chemical fuels for the Gas-Burning Generator. Each entry is \"<chemical id>;<energy in FE per mB>;<max mB burned per tick>\",",
                    "for example \"mekanism:hydrogen;80;256\". The generator burns up to maxBurnPerTick mB per tick when its tank is full (less when it is",
                    "emptier). Listed chemicals replace the values of the mekanism:chemical_attribute_fuel data map (hydrogen's energy also sets the",
                    "Electrolytic Separator's energy use and the Gas-Burning Generator's buffer); chemicals that are not listed keep their data map value.",
                    "Leave empty to use only the data map.")
              .defineListAllowEmpty("fuels", () -> new ArrayList<>(List.of("mekanism:hydrogen;80;256", "mekanism:ethene;11280;6")), () -> "mekanism:hydrogen;80;256",
                    FuelConfig::isValidEntry));
        configSpec = builder.build();
    }

    /**
     * {@return the configured fuel for the chemical, or {@code null} to use the data map value}
     */
    @Nullable
    public ChemicalFuel getOverride(Identifier chemical) {
        if (!isLoaded()) {
            return null;
        }
        List<? extends String> entries = fuels.get();
        if (entries != parsedFrom) {
            Map<Identifier, ChemicalFuel> parsed = new HashMap<>();
            for (String entry : entries) {
                String[] parts = entry.split(";");
                parsed.put(Identifier.parse(parts[0].trim()), new ChemicalFuel(Integer.parseInt(parts[2].trim()), Integer.parseInt(parts[1].trim())));
            }
            overrides = Map.copyOf(parsed);
            parsedFrom = entries;
        }
        return overrides.get(chemical);
    }

    private static boolean isValidEntry(Object entry) {
        if (!(entry instanceof String string)) {
            return false;
        }
        String[] parts = string.split(";");
        if (parts.length != 3 || Identifier.tryParse(parts[0].trim()) == null) {
            return false;
        }
        try {
            return Integer.parseInt(parts[1].trim()) > 0 && Integer.parseInt(parts[2].trim()) > 0;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    @Override
    public String getFileName() {
        return "fuels";
    }

    @Override
    public String getTranslation() {
        return "Fuel Config";
    }

    @Override
    public ModConfigSpec getConfigSpec() {
        return configSpec;
    }

    @Override
    public MekanismConfigType getConfigType() {
        return MekanismConfigType.SYNCED;
    }
}
