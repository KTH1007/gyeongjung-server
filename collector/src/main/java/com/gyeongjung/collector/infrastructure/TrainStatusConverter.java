package com.gyeongjung.collector.infrastructure;

import com.gyeongjung.collector.TrainStatus;
import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

// 서울 코드를 TINYINT로 저장한다. 순서(ordinal)로 저장하면 enum 순서가 바뀔 때 값의 뜻이 조용히 바뀐다.
@Converter
final class TrainStatusConverter implements AttributeConverter<TrainStatus, Integer> {

    @Override
    public Integer convertToDatabaseColumn(TrainStatus status) {
        return Integer.valueOf(status.code());
    }

    @Override
    public TrainStatus convertToEntityAttribute(Integer code) {
        return TrainStatus.fromCode(String.valueOf(code))
                .orElseThrow(() -> new IllegalStateException("모르는 열차 상태 코드: " + code));
    }
}
