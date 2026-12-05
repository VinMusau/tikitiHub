-- Baseline: the schema as of the first Flyway release, exactly as Hibernate 7 generates it for MySQL.
-- Constraint names are Hibernate's deterministic ones, so they match databases that were created by
-- ddl-auto=update before Flyway. Those databases skip this file: they are baselined at version 1.
-- Never edit this file once released; add V2__..., V3__... instead.

CREATE TABLE users (
  enabled bit(1) NOT NULL,
  id bigint NOT NULL AUTO_INCREMENT,
  email varchar(255) NOT NULL,
  full_name varchar(255) NOT NULL,
  password varchar(255) NOT NULL,
  verification_token varchar(255) DEFAULT NULL,
  role enum('ROLE_ADMIN','ROLE_AGENT','ROLE_CUSTOMER') NOT NULL,
  PRIMARY KEY (id),
  CONSTRAINT UK6dotkott2kjsp8vw4d0m25fb7 UNIQUE (email)
) ENGINE=InnoDB;

CREATE TABLE tickets (
  price decimal(38,2) NOT NULL,
  created_at datetime(6) DEFAULT NULL,
  event_date datetime(6) NOT NULL,
  id bigint NOT NULL AUTO_INCREMENT,
  organizer_id bigint NOT NULL,
  description text,
  event_name varchar(255) NOT NULL,
  image_url text,
  venue varchar(255) NOT NULL,
  status enum('CANCELLED','EXPIRED','SOLD_OUT','UPCOMING') NOT NULL,
  PRIMARY KEY (id),
  CONSTRAINT FK8tc75u19f9889kkp2s5r3vo5s FOREIGN KEY (organizer_id) REFERENCES users (id)
) ENGINE=InnoDB;

CREATE TABLE ticket_tiers (
  price decimal(38,2) NOT NULL,
  remaining_quantity int NOT NULL,
  total_quantity int NOT NULL,
  id bigint NOT NULL AUTO_INCREMENT,
  ticket_id bigint NOT NULL,
  name varchar(255) NOT NULL,
  PRIMARY KEY (id),
  CONSTRAINT FKnl4lbvakhsabfdvskhewxb6em FOREIGN KEY (ticket_id) REFERENCES tickets (id)
) ENGINE=InnoDB;

CREATE TABLE bookings (
  quantity int NOT NULL,
  created_at datetime(6) DEFAULT NULL,
  id bigint NOT NULL AUTO_INCREMENT,
  scanned_at datetime(6) DEFAULT NULL,
  ticket_id bigint NOT NULL,
  ticket_tier_id bigint DEFAULT NULL,
  user_id bigint NOT NULL,
  qr_redemption_token varchar(255) NOT NULL,
  status varchar(255) NOT NULL,
  PRIMARY KEY (id),
  CONSTRAINT UK39tryo7jl8d3r3p1ueltntg3a UNIQUE (qr_redemption_token),
  CONSTRAINT FK4b9191iavg41f9m5gwoyyr8wi FOREIGN KEY (ticket_tier_id) REFERENCES ticket_tiers (id),
  CONSTRAINT FKeyog2oic85xg7hsu2je2lx3s6 FOREIGN KEY (user_id) REFERENCES users (id),
  CONSTRAINT FKs2r2u5tr1glj35lwu65s67d6n FOREIGN KEY (ticket_id) REFERENCES tickets (id)
) ENGINE=InnoDB;

CREATE TABLE transactions (
  quantity int DEFAULT NULL,
  total_amount decimal(38,2) DEFAULT NULL,
  created_at datetime(6) DEFAULT NULL,
  id bigint NOT NULL AUTO_INCREMENT,
  ticket_id bigint NOT NULL,
  tier_id bigint DEFAULT NULL,
  user_id bigint NOT NULL,
  checkout_requestid varchar(255) DEFAULT NULL,
  mpesa_receipt_number varchar(255) DEFAULT NULL,
  phone_number varchar(255) DEFAULT NULL,
  status varchar(255) NOT NULL,
  PRIMARY KEY (id),
  CONSTRAINT FK2270mftdhkp124xt2d801pj2g FOREIGN KEY (ticket_id) REFERENCES tickets (id),
  CONSTRAINT FKpksxs2c29bevnr6xwkdjvi915 FOREIGN KEY (tier_id) REFERENCES ticket_tiers (id),
  CONSTRAINT FKqwv7rmvc8va8rep7piikrojds FOREIGN KEY (user_id) REFERENCES users (id)
) ENGINE=InnoDB;
