-- Movimentações relevantes detectadas na janela deslizante (DetectorMovimento).
CREATE TABLE alerta (
    id                  BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    simbolo             VARCHAR(20)    NOT NULL,
    direcao             VARCHAR(10)    NOT NULL CHECK (direcao IN ('SUBIU', 'CAIU')),
    preco_referencia    NUMERIC(20, 8) NOT NULL,
    preco_atual         NUMERIC(20, 8) NOT NULL,
    variacao_percentual NUMERIC(10, 4) NOT NULL,
    janela_minutos      INTEGER        NOT NULL,
    detectado_em        TIMESTAMPTZ    NOT NULL,
    notificado_em       TIMESTAMPTZ
);

-- cooldown ("último alerta da moeda") e resumo do dia ("alertas entre X e Y")
CREATE INDEX idx_alerta_simbolo_detectado_em ON alerta (simbolo, detectado_em DESC);
CREATE INDEX idx_alerta_detectado_em ON alerta (detectado_em);

-- Um resumo por dia (UTC). provedor/modelo ficam nulos quando nenhuma IA respondeu.
CREATE TABLE resumo_diario (
    id         BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    data       DATE         NOT NULL UNIQUE,
    provedor   VARCHAR(50),
    modelo     VARCHAR(100),
    texto      TEXT         NOT NULL,
    criado_em  TIMESTAMPTZ  NOT NULL,
    enviado_em TIMESTAMPTZ
);
