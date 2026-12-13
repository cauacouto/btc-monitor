-- Mensagens agendadas já publicadas no canal: abertura do dia (e, depois, o resumo semanal).
-- Uma linha por tipo e data de referência; existe = já saiu, então as rodadas extras não repetem.
-- tipo sem CHECK: um tipo novo entra sem migração.
CREATE TABLE publicacao (
    id         BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tipo       VARCHAR(20)  NOT NULL,
    referencia DATE         NOT NULL,
    texto      TEXT         NOT NULL,
    provedor   VARCHAR(50),
    modelo     VARCHAR(100),
    enviado_em TIMESTAMPTZ  NOT NULL,
    UNIQUE (tipo, referencia)
);
