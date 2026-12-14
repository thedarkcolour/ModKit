/*
 * MIT License
 *
 * Copyright (c) 2026 thedarkcolour
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 */

package thedarkcolour.modkit.data;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.client.data.models.model.ItemModelUtils;
import net.minecraft.client.data.models.model.ModelInstance;
import net.minecraft.client.renderer.item.ClientItem;
import net.minecraft.client.renderer.item.ItemModel;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponentInitializers;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.CachedOutput;
import net.minecraft.data.DataProvider;
import net.minecraft.data.PackOutput;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.SpawnEggItem;
import net.minecraft.world.level.ItemLike;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import thedarkcolour.modkit.MKUtils;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.VarHandle;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * Item model provider that uses vanilla's model generation utilities.
 * Provides the same API as the old NeoForge ItemModelProvider for easy migration.
 */
@SuppressWarnings({"UnusedReturnValue", "unused"})
public class MKItemModelProvider implements DataProvider {
    private static final VarHandle COMPONENT_INITIALIZERS;
    private static final VarHandle INITIALIZER_KEY;
    private static final MethodHandle INITIALIZER_RUN;

    static {
        try {
            MethodHandles.Lookup lookup = MethodHandles.privateLookupIn(DataComponentInitializers.class, MethodHandles.lookup());
            COMPONENT_INITIALIZERS = lookup.findVarHandle(DataComponentInitializers.class, "initializers", List.class);

            Class<?> entryClass = lookup.findClass(DataComponentInitializers.class.getName() + "$InitializerEntry");
            INITIALIZER_KEY = lookup.findVarHandle(entryClass, "key", ResourceKey.class);
            INITIALIZER_RUN = lookup.findVirtual(entryClass, "run", MethodType.methodType(void.class, DataComponentMap.Builder.class, HolderLookup.Provider.class));
        } catch (ReflectiveOperationException e) {
            throw new RuntimeException(e);
        }
    }

    private final PackOutput output;
    private final CompletableFuture<HolderLookup.Provider> registries;
    private final String modid;
    private final Logger logger;
    private final boolean generate3dBlockItems;
    private final boolean generate2dItems;
    private final boolean generateSpawnEggs;
    @Nullable
    private final Consumer<MKItemModelProvider> addItemModels;

    private final Map<Identifier, ModelInstance> models = new HashMap<>();
    private final Map<Item, ItemModel.Unbaked> itemDefinitions = new HashMap<>();
    private final Set<Identifier> excluded = new HashSet<>();

    @ApiStatus.Internal
    public MKItemModelProvider(PackOutput output,
                               CompletableFuture<HolderLookup.Provider> registries,
                               Logger logger,
                               boolean generate3dBlockItems,
                               boolean generate2dItems,
                               boolean generateSpawnEggs,
                               @Nullable Consumer<MKItemModelProvider> addItemModels) {
        this.output = output;
        this.registries = registries;
        this.modid = output.getModIdOrThrow();
        this.logger = logger;
        this.generate3dBlockItems = generate3dBlockItems;
        this.generate2dItems = generate2dItems;
        this.generateSpawnEggs = generateSpawnEggs;
        this.addItemModels = addItemModels;
    }

    /**
     * If any of {@link #generate2dItems}, {@link #generate3dBlockItems}, {@link #generateSpawnEggs} are true,
     * this method prevents the specified item from having a model generated.
     *
     * @param item Will have no models automatically generated by ModKit (can still add them in #addItemModels)
     */
    public void exclude(ItemLike item) {
        excluded.add(itemModelLocation(itemId(item)));
    }

    /**
     * Makes a 2d single layer item like hopper, gold ingot, or redstone dust item models
     */
    public void generic2d(ItemLike item) {
        generic2d(itemId(item));
    }

    /**
     * Makes a 2d single layer item like hopper, gold ingot, or redstone dust item models
     */
    public void generic2d(Identifier itemId) {
        layer0(itemId, "item/generated");
    }

    /**
     * Makes a 2d single layer item with special transformations like the pickaxe or sword models.
     */
    public void handheld(ItemLike item) {
        handheld(itemId(item.asItem()));
    }

    /**
     * Makes a 2d single layer item with special transformations like the pickaxe or sword models.
     */
    public void handheld(Identifier itemId) {
        layer0(itemId, "item/handheld");
    }

    /**
     * Creates a layer0 item model with the specified parent.
     */
    public void layer0(Identifier itemId, String parentName) {
        Identifier modelLoc = itemModelLocation(itemId);
        Identifier texture = Identifier.fromNamespaceAndPath(itemId.getNamespace(), "item/" + itemId.getPath());

        ModelInstance model = () -> {
            JsonObject json = new JsonObject();
            json.addProperty("parent", parentName);
            JsonObject textures = new JsonObject();
            textures.addProperty("layer0", texture.toString());
            json.add("textures", textures);
            return json;
        };

        this.models.put(modelLoc, model);
        registerItemDefinition(itemId, modelLoc);
    }

    /**
     * Makes a 3d cube of a block for item model (references block model as parent)
     */
    public void generic3d(ItemLike item) {
        generic3d(itemId(item.asItem()));
    }

    /**
     * Makes a 3d cube of a block for item model (references block model as parent)
     */
    public void generic3d(Identifier itemId) {
        Identifier modelLoc = itemModelLocation(itemId);
        Identifier parent = Identifier.fromNamespaceAndPath(itemId.getNamespace(), "block/" + itemId.getPath());

        ModelInstance model = () -> {
            JsonObject json = new JsonObject();
            json.addProperty("parent", parent.toString());
            return json;
        };

        this.models.put(modelLoc, model);
        registerItemDefinition(itemId, modelLoc);
    }

    /**
     * Creates a spawn egg item model.
     */
    public void spawnEgg(ItemLike item) {
        spawnEgg(itemId(item));
    }

    /**
     * Creates a spawn egg item model.
     */
    public void spawnEgg(Identifier itemId) {
        Identifier modelLoc = itemModelLocation(itemId);

        ModelInstance model = () -> {
            JsonObject json = new JsonObject();
            json.addProperty("parent", "item/template_spawn_egg");
            return json;
        };

        this.models.put(modelLoc, model);
        registerItemDefinition(itemId, modelLoc);
    }

    /**
     * Creates a simple item model with the given parent.
     */
    public void withParent(ItemLike item, Identifier parent) {
        withParent(itemId(item), parent);
    }

    /**
     * Creates a simple item model with the given parent.
     */
    public void withParent(Identifier itemId, Identifier parent) {
        Identifier modelLoc = itemModelLocation(itemId);

        ModelInstance model = () -> {
            JsonObject json = new JsonObject();
            json.addProperty("parent", parent.toString());
            return json;
        };

        this.models.put(modelLoc, model);
        registerItemDefinition(itemId, modelLoc);
    }

    /**
     * Registers a custom item definition for the given item.
     * Use {@link ItemModelUtils} to create the model (e.g., plainModel, tintedModel, conditional, select, etc.).
     *
     * @param item  The item to register the definition for
     * @param model The unbaked item model definition
     */
    public void itemDefinition(ItemLike item, ItemModel.Unbaked model) {
        this.itemDefinitions.put(item.asItem(), model);
    }

    private void registerItemDefinition(Identifier itemId, Identifier modelLoc) {
        Item item = BuiltInRegistries.ITEM.getValue(itemId);
        if (item != Items.AIR) {
            this.itemDefinitions.put(item, ItemModelUtils.plainModel(modelLoc));
        }
    }

    private Identifier itemModelLocation(Identifier itemId) {
        return Identifier.fromNamespaceAndPath(itemId.getNamespace(), "item/" + itemId.getPath());
    }

    public Identifier itemId(ItemLike item) {
        if (BuiltInRegistries.ITEM.containsValue(item.asItem())) {
            return BuiltInRegistries.ITEM.getKey(item.asItem());
        } else {
            throw new IllegalStateException("Item " + item.asItem() + " does not exist in item registry");
        }
    }

    /**
     * Checks for tools and melee weapons (sword, pickaxe, axe, shovel, hoe), which have both the tool and weapon
     * components. Other items with only the tool component, like shears, use flat models in Vanilla.
     * <p>
     * Neither {@link Item#components()} nor item tags can be used here, as they are not loaded during data generation.
     * {@link DataComponentInitializers#build} does not work either, because it creates the components of every item in
     * the game, and some of those cannot be created without tags. So only the initializers of this mod's items are run.
     */
    private Set<Item> findHandheldItems(HolderLookup.Provider registries) {
        Set<Item> handheldItems = new HashSet<>();

        for (Object entry : (List<?>) COMPONENT_INITIALIZERS.get(BuiltInRegistries.DATA_COMPONENT_INITIALIZERS)) {
            ResourceKey<?> key = (ResourceKey<?>) INITIALIZER_KEY.get(entry);

            if (!key.isFor(Registries.ITEM) || !key.identifier().getNamespace().equals(this.modid)) {
                continue;
            }

            DataComponentMap.Builder builder = DataComponentMap.builder();

            try {
                INITIALIZER_RUN.invoke(entry, builder, registries);
            } catch (Throwable e) {
                // ex. a music disc whose song is not registered during data generation
                this.logger.warn("Failed to create components for item {}, so it will not be detected as a handheld", key.identifier(), e);
                continue;
            }

            DataComponentMap components = builder.build();
            if (components.has(DataComponents.TOOL) && components.has(DataComponents.WEAPON)) {
                handheldItems.add(BuiltInRegistries.ITEM.getValue(key.identifier()));
            }
        }

        return handheldItems;
    }

    @Override
    public CompletableFuture<?> run(CachedOutput cache) {
        return this.registries.thenCompose(provider -> run(cache, provider));
    }

    private CompletableFuture<?> run(CachedOutput cache, HolderLookup.Provider registries) {
        models.clear();
        itemDefinitions.clear();
        excluded.clear();

        // Auto-generate models based on settings
        if (generate3dBlockItems || generate2dItems || generateSpawnEggs) {
            Set<Item> handheldItems = generate2dItems ? findHandheldItems(registries) : Set.of();

            MKUtils.forModRegistry(Registries.ITEM, modid, (id, item) -> {
                if (generate3dBlockItems && item instanceof BlockItem) {
                    generic3d(id);
                } else if (generateSpawnEggs && item instanceof SpawnEggItem) {
                    spawnEgg(id);
                } else if (generate2dItems) {
                    if (handheldItems.contains(item)) {
                        this.logger.info("Detected item {} as a handheld, autogenerating handheld model (this can be manually overridden)", id);
                        handheld(id);
                    } else {
                        generic2d(id);
                    }
                }
            });
        }

        // Run user-provided model additions
        if (addItemModels != null) {
            addItemModels.accept(this);
        }

        // Remove excluded models and item definitions
        for (Identifier exclusion : excluded) {
            models.remove(exclusion);
            // Also remove item definition for excluded items
            Item excludedItem = BuiltInRegistries.ITEM.getValue(
                    Identifier.fromNamespaceAndPath(exclusion.getNamespace(), exclusion.getPath().replace("item/", ""))
            );
            if (!BuiltInRegistries.ITEM.getDefaultKey().equals(exclusion)) {
                itemDefinitions.remove(excludedItem);
            }
        }

        Path basePath = output.getOutputFolder(PackOutput.Target.RESOURCE_PACK);

        // Save all item models
        CompletableFuture<?>[] modelFutures = new CompletableFuture<?>[models.size()];
        int i = 0;
        for (Map.Entry<Identifier, ModelInstance> entry : models.entrySet()) {
            Identifier modelLoc = entry.getKey();
            Path outputPath = basePath.resolve(modelLoc.getNamespace())
                    .resolve("models")
                    .resolve(modelLoc.getPath() + ".json");
            JsonElement json = entry.getValue().get();
            modelFutures[i++] = DataProvider.saveStable(cache, json, outputPath);
        }

        // Save all item definitions
        CompletableFuture<?> itemDefinitionsFuture = DataProvider.saveAll(
                cache,
                ClientItem.CODEC,
                item -> basePath.resolve(item.builtInRegistryHolder().key().identifier().getNamespace())
                        .resolve("items")
                        .resolve(item.builtInRegistryHolder().key().identifier().getPath() + ".json"),
                itemDefinitions.entrySet().stream().collect(
                        java.util.stream.Collectors.toMap(
                                Map.Entry::getKey,
                                e -> new ClientItem(e.getValue(), ClientItem.Properties.DEFAULT)
                        )
                )
        );

        return CompletableFuture.allOf(modelFutures).thenCompose(v -> itemDefinitionsFuture);
    }

    @Override
    public String getName() {
        return "ModKit Item Models for mod '" + this.modid + "'";
    }
}
