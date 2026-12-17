package dev.studyforge.infrastructure;

public interface ObjectStore {
    default boolean ready() throws Exception {
        return true;
    }

    void put(String key, byte[] bytes, String contentType);

    byte[] get(String key);

    void remove(String key);
}
