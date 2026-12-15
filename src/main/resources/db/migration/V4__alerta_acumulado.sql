-- Alerta "segue caindo/subindo": o movimento somado desde o topo/fundo de um alerta anterior
-- ainda dentro do cooldown (RegraMovimento.decidir). Alertas antigos são todos de janela.
ALTER TABLE alerta ADD COLUMN acumulado BOOLEAN NOT NULL DEFAULT FALSE;
