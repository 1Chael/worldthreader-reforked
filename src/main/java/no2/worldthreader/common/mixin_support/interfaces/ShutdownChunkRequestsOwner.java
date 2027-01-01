package no2.worldthreader.common.mixin_support.interfaces;

public interface ShutdownChunkRequestsOwner {
    void worldthreader$cancelPendingChunkRequests();
    void worldthreader$closeChunkRequests();
}
