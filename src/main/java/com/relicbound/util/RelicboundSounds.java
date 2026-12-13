package com.relicbound.util;

import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvent;

public final class RelicboundSounds {
    public static SoundEvent PHANTOM_BLINK;
    public static SoundEvent WHISPERWIND_THROW;
    public static SoundEvent WHISPERWIND_ZIP;
    public static SoundEvent SCYTHE_BOOMERANG;
    public static SoundEvent REAPER_WAVE;
    public static SoundEvent REAPER_CHAIN;
    public static SoundEvent BLACKHAND_VAULT;
    public static SoundEvent BLACKHAND_SLAM;
    public static SoundEvent SOUL_PIERCER;
    public static SoundEvent DAWNBREAKER_SANCTUARY;

    private RelicboundSounds() {
    }

    public static void register() {
        PHANTOM_BLINK = register("weapon.phantom_blink");
        WHISPERWIND_THROW = register("weapon.whisperwind_throw");
        WHISPERWIND_ZIP = register("weapon.whisperwind_zip");
        SCYTHE_BOOMERANG = register("weapon.scythe_boomerang");
        REAPER_WAVE = register("weapon.reaper_wave");
        REAPER_CHAIN = register("weapon.reaper_chain");
        BLACKHAND_VAULT = register("weapon.blackhand_vault");
        BLACKHAND_SLAM = register("weapon.blackhand_slam");
        SOUL_PIERCER = register("weapon.soul_piercer");
        DAWNBREAKER_SANCTUARY = register("weapon.dawnbreaker_sanctuary");
    }

    private static SoundEvent register(String name) {
        Identifier id = Identifier.fromNamespaceAndPath("relicbound", name);
        return Registry.register(BuiltInRegistries.SOUND_EVENT, id, SoundEvent.createVariableRangeEvent(id));
    }
}
