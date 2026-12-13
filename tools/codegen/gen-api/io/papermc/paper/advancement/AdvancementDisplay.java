package io.papermc.paper.advancement;

public interface AdvancementDisplay {
    io.papermc.paper.advancement.AdvancementDisplay.Frame frame();
    net.kyori.adventure.text.Component title();
    net.kyori.adventure.text.Component description();
    org.bukkit.inventory.ItemStack icon();
    boolean doesShowToast();
    boolean doesAnnounceToChat();
    boolean isHidden();
    org.bukkit.NamespacedKey backgroundPath();
    net.kyori.adventure.text.Component displayName();
    enum Frame {
        CHALLENGE, GOAL, TASK;
    }
}
