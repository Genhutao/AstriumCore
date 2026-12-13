package com.mcchajian.rt.advancement;

import io.papermc.paper.advancement.AdvancementDisplay;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.advancement.Advancement;
import org.bukkit.advancement.AdvancementRequirement;
import org.bukkit.advancement.AdvancementRequirements;
import org.bukkit.inventory.ItemStack;

import java.util.Collection;
import java.util.List;
import java.util.Objects;

/** Immutable Bukkit view of one supported definition. Player progress belongs to AdvancementService.Player. */
final class BukkitAdvancement implements Advancement {
    private final AdvancementDefinitions definitions;
    private final AdvancementDefinitions.Definition definition;
    private final NamespacedKey key;
    private final AdvancementRequirements requirements;
    private final AdvancementDisplay display;
    private final Component displayName;

    BukkitAdvancement(AdvancementDefinitions definitions, AdvancementDefinitions.Definition definition) {
        this.definitions = definitions;
        this.definition = definition;
        this.key = NamespacedKey.fromString(definition.id());
        List<AdvancementRequirement> groups = definition.requirements().stream()
                .<AdvancementRequirement>map(Requirement::new).toList();
        this.requirements = () -> groups;
        this.display = definition.display() == null ? null : new Display(definition.display());
        this.displayName = display == null ? Component.text(definition.id()) : display.displayName();
    }

    String id() {
        return definition.id();
    }

    @Override
    public NamespacedKey getKey() {
        return key;
    }

    @Override
    public Key key() {
        return key;
    }

    @Override
    public Collection<String> getCriteria() {
        return definition.criteria().keySet();
    }

    @Override
    public AdvancementRequirements getRequirements() {
        return requirements;
    }

    @Override
    public AdvancementDisplay getDisplay() {
        return display;
    }

    @Override
    public Component displayName() {
        return displayName;
    }

    @Override
    public Advancement getParent() {
        return definition.parent() == null ? null : AdvancementService.bukkitAdvancement(definition.parent());
    }

    @Override
    public Collection<Advancement> getChildren() {
        return definitions.children(definition.id()).stream()
                .<Advancement>map(child -> AdvancementService.bukkitAdvancement(child.id())).toList();
    }

    @Override
    public Advancement getRoot() {
        Advancement root = this;
        for (Advancement parent = root.getParent(); parent != null; parent = root.getParent()) {
            root = parent;
        }
        return root;
    }

    private record Requirement(List<String> getRequiredCriteria) implements AdvancementRequirement {
        @Override
        public boolean isStrict() {
            return getRequiredCriteria.size() == 1;
        }
    }

    private static final class Display implements AdvancementDisplay {
        private final AdvancementDefinitions.Display definition;
        private final Frame frame;
        private final Component title;
        private final Component description;
        private final NamespacedKey background;
        private final Component displayName;

        Display(AdvancementDefinitions.Display definition) {
            this.definition = definition;
            this.frame = switch (definition.frame()) {
                case 0 -> Frame.TASK;
                case 1 -> Frame.CHALLENGE;
                case 2 -> Frame.GOAL;
                default -> throw new IllegalArgumentException("Unknown advancement frame " + definition.frame());
            };
            this.title = Component.translatable(definition.titleKey());
            this.description = Component.translatable(definition.descriptionKey());
            this.background = definition.background() == null ? null : NamespacedKey.fromString(definition.background());
            NamedTextColor color = frame == Frame.CHALLENGE ? NamedTextColor.DARK_PURPLE : NamedTextColor.GREEN;
            Component hover = title.color(color).append(Component.newline()).append(description);
            this.displayName = Component.translatable("chat.square_brackets", title.hoverEvent(HoverEvent.showText(hover))).color(color);
        }

        @Override
        public Frame frame() {
            return frame;
        }

        @Override
        public Component title() {
            return title;
        }

        @Override
        public Component description() {
            return description;
        }

        @Override
        public ItemStack icon() {
            Material material = Objects.requireNonNull(Material.matchMaterial(definition.iconKey()),
                    () -> "Unknown advancement icon material " + definition.iconKey());
            return new ItemStack(material, definition.iconCount());
        }

        @Override
        public boolean doesShowToast() {
            return definition.showToast();
        }

        @Override
        public boolean doesAnnounceToChat() {
            return definition.announceChat();
        }

        @Override
        public boolean isHidden() {
            return definition.hidden();
        }

        @Override
        public NamespacedKey backgroundPath() {
            return background;
        }

        @Override
        public Component displayName() {
            return displayName;
        }
    }
}
