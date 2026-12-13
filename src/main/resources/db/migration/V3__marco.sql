-- Marcos de preço anunciados (DetectorMarco): a moeda cruzou um múltiplo do seu degrau.
-- Serve à regra "o mesmo marco não sai de novo em 24 h" (sobrevive a restart) e ao notificador.
CREATE TABLE marco (
    id            BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    simbolo       VARCHAR(20)    NOT NULL,
    valor         NUMERIC(20, 8) NOT NULL,
    direcao       VARCHAR(10)    NOT NULL CHECK (direcao IN ('SUBIU', 'CAIU')),
    preco_atual   NUMERIC(20, 8) NOT NULL,
    detectado_em  TIMESTAMPTZ    NOT NULL,
    notificado_em TIMESTAMPTZ
);

-- "esse marco saiu nas últimas 24 h?"
CREATE INDEX idx_marco_simbolo_valor_detectado_em ON marco (simbolo, valor, detectado_em DESC);
