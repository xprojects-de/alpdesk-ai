-- Our own tools an MCP key is offered at /mcp, switched per key (docs/architecture/mcp.md "The tools of a key"):
-- asking the assistant and searching the knowledge stay on for every key there is. Listing the documents is new with
-- 2.1.0 and starts off - a tenant admin turns it on for the keys that should see what the knowledge holds.
ALTER TABLE tenant_mcp_key ADD COLUMN asks_assistant BOOLEAN NOT NULL DEFAULT true;
ALTER TABLE tenant_mcp_key ADD COLUMN searches_knowledge BOOLEAN NOT NULL DEFAULT true;
ALTER TABLE tenant_mcp_key ADD COLUMN lists_documents BOOLEAN NOT NULL DEFAULT false;
