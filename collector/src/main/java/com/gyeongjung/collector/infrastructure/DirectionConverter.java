package com.gyeongjung.collector.infrastructure;

import com.gyeongjung.collector.Direction;
import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

// 서울 코드를 TINYINT로 저장한다. 순서(ordinal)로 저장하면 enum 순서가 바뀔 때 값의 뜻이 조용히 바뀐다.
@Converter
final class DirectionConverter implements AttributeConverter<Direction, Integer> {

    @Override
    public Integer convertToDatabaseColumn(Direction direction) {
        return Integer.valueOf(direction.code());
    }

    @Override
    public Direction convertToEntityAttribute(Integer code) {
        return Direction.fromCode(String.valueOf(code))
                .orElseThrow(() -> new IllegalStateException("모르는 방향 코드: " + code));
    }
}
