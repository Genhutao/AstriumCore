package io.papermc.paper.block.bed;

public interface BedEnterActionBridge {
    static io.papermc.paper.block.bed.BedEnterActionBridge instance() { throw new UnsupportedOperationException("stub"); }
    io.papermc.paper.block.bed.BedEnterProblem createTooFarAwayProblem();
    io.papermc.paper.block.bed.BedEnterProblem createObstructedProblem();
    io.papermc.paper.block.bed.BedEnterProblem createNotSafeProblem();
    io.papermc.paper.block.bed.BedEnterProblem createExplosionProblem();
    io.papermc.paper.block.bed.BedEnterProblem createOtherProblem();
}
