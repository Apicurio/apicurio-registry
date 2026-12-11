-- *********************************************************************
-- DDL for the Apicurio Registry - Database: postgresql
-- Upgrade Script from 115 to 116
-- *********************************************************************
-- Re-index the structured content of Agent Cards, so the kid each signature claims (kind 'signer')
-- and the '<jku>#<kid>' signer identity of each signature naming a jku (kind 'signer-jku') are indexed
-- for Agent Cards stored before they were extracted.

UPGRADER:io.apicurio.registry.storage.impl.sql.upgrader.AgentCardStructuredContentUpgrader;

UPDATE apicurio SET propValue = 116 WHERE propName = 'db_version';
