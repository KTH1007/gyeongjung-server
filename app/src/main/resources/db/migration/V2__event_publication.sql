-- Spring Modulith 이벤트 발행 기록(아웃박스). 컬럼은 Modulith의 JPA 엔티티가 정한다.
-- serialized_event는 Hibernate 기본 varchar(255)로는 이벤트(위치 26개에 6,285바이트)가 안 들어가서 TEXT로,
-- status는 Modulith가 상태를 늘려도 마이그레이션이 필요 없게 enum 대신 VARCHAR로 둔다.
CREATE TABLE event_publication (
    id                     BINARY(16)   NOT NULL,
    listener_id            VARCHAR(512) NOT NULL,
    event_type             VARCHAR(512) NOT NULL,
    serialized_event       TEXT         NOT NULL,
    publication_date       DATETIME(6)  NOT NULL,
    completion_date        DATETIME(6)  NULL,
    last_resubmission_date DATETIME(6)  NULL,
    completion_attempts    INT          NOT NULL,
    status                 VARCHAR(20)  NULL,
    PRIMARY KEY (id)
);
