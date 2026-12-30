package io.papermc.paper.block.bed;

public interface BedRuleResult {
    BedRuleResult ALLOWED = () -> true;
    BedRuleResult TOO_MUCH_LIGHT = () -> false;
    BedRuleResult NEVER = () -> false;

    boolean success();
}
