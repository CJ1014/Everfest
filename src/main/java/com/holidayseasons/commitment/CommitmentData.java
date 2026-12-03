package com.holidayseasons.commitment;

import com.holidayseasons.EverFest;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.saveddata.SavedData;

/** World-saved festival roles. Each record is one string entry, so a malformed entry is dropped on load, never fatal. */
public final class CommitmentData extends SavedData {
    public static final String FILE_ID = "holidayseasons_commitments";
    public static final Factory<CommitmentData> FACTORY = new Factory<>(CommitmentData::new, (tag, reg) -> {
        CommitmentData d = new CommitmentData();
        int dropped = 0;
        for (String k : tag.getAllKeys()) {
            if (!d.book.restore(k, Commitment.decode(tag.getString(k)))) dropped++;
        }
        if (dropped > 0) EverFest.LOGGER.warn("EverFest: dropped {} unreadable festival role records", dropped);
        return d;
    }, null);

    final CommitmentBook book = new CommitmentBook();

    public CommitmentBook book() {
        return book;
    }

    @Override
    public CompoundTag save(CompoundTag tag, net.minecraft.core.HolderLookup.Provider registries) {
        book.records().forEach((k, c) -> tag.putString(k, c.encode()));
        return tag;
    }
}
