package com.gyeongjung.collector.application.port.out;

public interface CollectorLock {

    // 폴링 전마다 부른다. 쥐고 있으면 아직 내 것인지 확인하고, 잃었으면 다시 얻어 본다.
    boolean tryAcquire();

    void release();
}
