package net.meatwo310.sidedmods.config;

import net.neoforged.api.distmarker.Dist;

public enum Side {
    CLIENT,
    SERVER;

    public static Side from(Dist dist) {
        return dist == Dist.CLIENT ? CLIENT : SERVER;
    }
}
