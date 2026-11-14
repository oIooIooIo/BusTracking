ALTER TABLE employee ADD COLUMN card_sn_format varchar(10) NOT NULL DEFAULT 'HEX'
    CHECK (card_sn_format IN ('HEX','DECIMAL'));
