-- Periodo em que nao se atende: folga, ferias, feriado, compromisso.
-- professional_id nulo = bloqueia a empresa inteira. end_at e exclusivo.
CREATE TABLE schedule_block
(
    id                 VARCHAR(38) NOT NULL,
    company_id         VARCHAR(38) NOT NULL,
    professional_id    VARCHAR(38),

    start_at           TIMESTAMP   NOT NULL,
    end_at             TIMESTAMP   NOT NULL,
    reason             VARCHAR(200),

    created_at         TIMESTAMP   NOT NULL,
    updated_at         TIMESTAMP,
    created_by_user_id VARCHAR(38),
    updated_by_user_id VARCHAR(38),
    version            INTEGER,

    CONSTRAINT pk_schedule_block
        PRIMARY KEY (id),

    CONSTRAINT fk_schedule_block_company
        FOREIGN KEY (company_id) REFERENCES company (id),

    CONSTRAINT fk_schedule_block_professional
        FOREIGN KEY (professional_id) REFERENCES professional (id) ON DELETE CASCADE,

    CONSTRAINT ck_schedule_block_period
        CHECK (start_at < end_at)
);

CREATE INDEX idx_schedule_block_company_period
    ON schedule_block (company_id, start_at, end_at);
