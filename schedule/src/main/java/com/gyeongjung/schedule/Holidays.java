package com.gyeongjung.schedule;

import java.time.LocalDate;

public interface Holidays {

    boolean contains(LocalDate date);
}
