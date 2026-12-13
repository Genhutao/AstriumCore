package io.papermc.paper.math;

public interface Rotations {
    io.papermc.paper.math.Rotations ZERO = null;
    static io.papermc.paper.math.Rotations ofDegrees(double p0, double p1, double p2) { throw new UnsupportedOperationException("stub"); }
    double x();
    double y();
    double z();
    io.papermc.paper.math.Rotations withX(double p0);
    io.papermc.paper.math.Rotations withY(double p0);
    io.papermc.paper.math.Rotations withZ(double p0);
    io.papermc.paper.math.Rotations add(double p0, double p1, double p2);
    default io.papermc.paper.math.Rotations subtract(double p0, double p1, double p2) { throw new UnsupportedOperationException("stub"); }
}
