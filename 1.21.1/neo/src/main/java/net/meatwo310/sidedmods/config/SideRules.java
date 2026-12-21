package net.meatwo310.sidedmods.config;

import net.meatwo310.sidedmods.ModSelector;

public record SideRules(ModSelector mods, String modsKey, ModSelector serviceJars, String serviceJarsKey) {}
