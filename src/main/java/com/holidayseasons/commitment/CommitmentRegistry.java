package com.holidayseasons.commitment;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.holidayseasons.EverFest;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.SimpleJsonResourceReloadListener;
import net.minecraft.util.profiling.ProfilerFiller;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Loads festival roles from datapacks ({@code data/<ns>/everfest/commitment/*.json}). An invalid file disables only that
 * role and logs a warning; it is never fatal.
 */
public final class CommitmentRegistry extends SimpleJsonResourceReloadListener {
    public static final String DIRECTORY = "everfest/commitment";
    private static final Gson GSON = new GsonBuilder().create();
    private static volatile Map<String, CommitmentDefinition> definitions = Map.of();

    public CommitmentRegistry() {
        super(GSON, DIRECTORY);
    }

    @Override
    protected void apply(Map<ResourceLocation, JsonElement> files, ResourceManager resourceManager, ProfilerFiller profiler) {
        Map<String, CommitmentDefinition> loaded = new LinkedHashMap<>();
        files.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(e -> {
            CommitmentDefinition.Parsed p = CommitmentDefinition.parse(e.getKey().toString(), e.getValue());
            if (p.ok()) loaded.put(p.definition().id(), p.definition());
            else EverFest.LOGGER.warn("EverFest: festival role {} disabled: {}", e.getKey(), p.error());
        });
        definitions = Collections.unmodifiableMap(loaded);
        EverFest.LOGGER.info("EverFest: loaded {} festival roles: {}", loaded.size(), loaded.keySet());
    }

    public static Map<String, CommitmentDefinition> definitions() {
        return definitions;
    }
}
