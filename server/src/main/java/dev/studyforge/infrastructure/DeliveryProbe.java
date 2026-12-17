package dev.studyforge.infrastructure;

@FunctionalInterface
public interface DeliveryProbe {
    boolean reachable() throws Exception;
}
