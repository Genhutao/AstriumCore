package io.papermc.paper.block.bed;

public interface BedRuleResult {
    io.papermc.paper.block.bed.BedRuleResult ALLOWED = null;
    io.papermc.paper.block.bed.BedRuleResult TOO_MUCH_LIGHT = null;
    io.papermc.paper.block.bed.BedRuleResult NEVER = null;
    boolean success();
}
