package io.papermc.paper.datacomponent.item;

public interface ItemAdventurePredicate {
    static io.papermc.paper.datacomponent.item.ItemAdventurePredicate itemAdventurePredicate(java.util.List<io.papermc.paper.block.BlockPredicate> p0) { throw new UnsupportedOperationException("stub"); }
    static io.papermc.paper.datacomponent.item.ItemAdventurePredicate.Builder itemAdventurePredicate() { throw new UnsupportedOperationException("stub"); }
    java.util.List<io.papermc.paper.block.BlockPredicate> predicates();
    public interface Builder extends io.papermc.paper.datacomponent.DataComponentBuilder<io.papermc.paper.datacomponent.item.ItemAdventurePredicate> {
        io.papermc.paper.datacomponent.item.ItemAdventurePredicate.Builder addPredicate(io.papermc.paper.block.BlockPredicate p0);
        io.papermc.paper.datacomponent.item.ItemAdventurePredicate.Builder addPredicates(java.util.List<io.papermc.paper.block.BlockPredicate> p0);
    }
}
