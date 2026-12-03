-- An OpenAI-compatible server that wants an API version with every call: Azure OpenAI's addresses of the form
-- .../openai/deployments/<deployment> answer 404 without "?api-version=...". Sent as that query parameter; NULL: none.
ALTER TABLE ai_model ADD COLUMN api_version TEXT;
