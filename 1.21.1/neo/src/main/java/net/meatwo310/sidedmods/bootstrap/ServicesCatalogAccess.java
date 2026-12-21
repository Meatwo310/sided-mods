package net.meatwo310.sidedmods.bootstrap;

import sun.misc.Unsafe;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class ServicesCatalogAccess {
    private final Map<String, List<Object>> services;
    private final MethodHandle moduleOf;
    private final MethodHandle nameOf;

    private ServicesCatalogAccess(Map<String, List<Object>> services, MethodHandle moduleOf, MethodHandle nameOf) {
        this.services = services;
        this.moduleOf = moduleOf;
        this.nameOf = nameOf;
    }

    static ServicesCatalogAccess forLayer(ModuleLayer layer) throws Throwable {
        MethodHandles.Lookup lookup = implLookup();
        Class<?> catalogClass = Class.forName("jdk.internal.module.ServicesCatalog");
        Class<?> providerClass = Class.forName("jdk.internal.module.ServicesCatalog$ServiceProvider");
        Object catalog = lookup.findVirtual(ModuleLayer.class, "getServicesCatalog", MethodType.methodType(catalogClass)).invoke(layer);
        @SuppressWarnings("unchecked")
        Map<String, List<Object>> services = (Map<String, List<Object>>) lookup.findGetter(catalogClass, "map", Map.class).invoke(catalog);
        MethodHandle moduleOf = lookup.findVirtual(providerClass, "module", MethodType.methodType(Module.class));
        MethodHandle nameOf = lookup.findVirtual(providerClass, "providerName", MethodType.methodType(String.class));
        return new ServicesCatalogAccess(services, moduleOf, nameOf);
    }

    List<String> providersBefore(String serviceName, String providerName) throws Throwable {
        List<Object> providers = services.get(serviceName);
        if (providers == null) return List.of();
        var before = new ArrayList<String>();
        for (Object provider : List.copyOf(providers)) {
            String name = (String) nameOf.invoke(provider);
            if (name.equals(providerName)) return List.copyOf(before);
            before.add(name);
        }
        return List.of();
    }

    // The per-service lists are live CopyOnWriteArrayLists.
    Map<String, List<String>> removeServices(Set<Module> modules) throws Throwable {
        var removed = new LinkedHashMap<String, List<String>>();
        for (var entry : services.entrySet()) {
            var names = new ArrayList<String>();
            for (Object provider : List.copyOf(entry.getValue())) {
                if (modules.contains((Module) moduleOf.invoke(provider)) && entry.getValue().remove(provider)) {
                    names.add((String) nameOf.invoke(provider));
                }
            }
            if (!names.isEmpty()) removed.put(entry.getKey(), names);
        }
        return removed;
    }

    static MethodHandles.Lookup implLookup() throws ReflectiveOperationException {
        Field unsafeField = Unsafe.class.getDeclaredField("theUnsafe");
        unsafeField.setAccessible(true);
        Unsafe unsafe = (Unsafe) unsafeField.get(null);
        Field lookupField = MethodHandles.Lookup.class.getDeclaredField("IMPL_LOOKUP");
        @SuppressWarnings("deprecation")
        MethodHandles.Lookup lookup = (MethodHandles.Lookup) unsafe.getObject(unsafe.staticFieldBase(lookupField), unsafe.staticFieldOffset(lookupField));
        return lookup;
    }
}
