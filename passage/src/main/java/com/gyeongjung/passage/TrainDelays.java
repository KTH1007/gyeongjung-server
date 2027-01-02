package com.gyeongjung.passage;

import java.util.Collection;
import java.util.Map;

public interface TrainDelays {

    // 오늘 마지막으로 비교할 수 있었던 역에서 얼마나 늦었는지다. 비교한 적이 없는 열차도 UNKNOWN으로 들어 있다.
    Map<String, Delay> latest(Collection<String> trainNos);
}
