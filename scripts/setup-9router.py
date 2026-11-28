"""Verify a remote 9Router gateway without storing credentials or IDE settings."""
import argparse
import getpass
import json
import re
import urllib.error
import urllib.parse
import urllib.request
from automation import main, require


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def endpoint(url):
    url = url.strip()
    parsed = urllib.parse.urlsplit(url)
    require(parsed.scheme == "https" and parsed.hostname and not parsed.username and not parsed.password
            and not parsed.query and not parsed.fragment and not re.search(r"[\s\\\x00-\x1f\x7f]", url),
            "Enter an HTTPS URL without embedded credentials, query parameters, or a fragment.")
    try:
        parsed.port
    except ValueError:
        raise ValueError("Invalid gateway port") from None
    base = url.rstrip("/")
    return base if base.endswith("/v1") else base + "/v1"


def model_ids(response):
    require(isinstance(response, dict) and isinstance(response.get("data"), list), "Invalid models response: expected a data array.")
    ids = []
    for model in response["data"]:
        value = model.get("id") if isinstance(model, dict) else None
        require(isinstance(value, str) and value.strip() and not re.search(r"[\x00-\x1f\x7f]", value), "Invalid model ID")
        ids.append(value)
    require(bool(ids), "The gateway returned no models. Configure a remote provider/model first.")
    return sorted(set(ids))


def setup():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--tunnel-url")
    parser.add_argument("--timeout-seconds", type=int, default=20)
    args = parser.parse_args()
    require(1 <= args.timeout_seconds <= 300, "Timeout must be between 1 and 300 seconds.")
    base = endpoint(args.tunnel_url or input("9Router HTTPS tunnel URL: "))
    key = getpass.getpass("9Router API key (hidden): ")
    require(bool(key) and not re.search(r"[\x00-\x1f\x7f]", key), "A nonempty API key without control characters is required.")
    request = urllib.request.Request(base + "/models", headers={"Authorization": "Bearer " + key})
    try:
        with urllib.request.build_opener(NoRedirect()).open(request, timeout=args.timeout_seconds) as response:
            data = json.load(response)
    except urllib.error.HTTPError as error:
        messages = {401: "Authentication failed (401). Check your API key.", 403: "Access denied (403).",
                    404: "Models endpoint not found (404).", 429: "Gateway rate limit reached (429)."}
        message = messages.get(error.code, "The tunnel redirected the request; use its final HTTPS API URL." if 300 <= error.code < 400
                               else "The gateway returned a server error. Check the remote service.")
        raise RuntimeError(message) from None
    except (OSError, ValueError):
        raise RuntimeError("Could not retrieve models. Check the tunnel URL, DNS, TLS certificates, timeout, and JSON response.") from None
    finally:
        key = None
        request.remove_header("Authorization")
    print("Gateway connection verified. Available model IDs:")
    print("\n".join(model_ids(data)))
    print(f"""
Complete setup in IntelliJ IDEA:
1. Install JetBrains AI Assistant from Settings > Plugins if needed.
2. Open Settings > Tools > AI Assistant > Providers & API keys.
3. Add an OpenAI-compatible third-party provider.
4. Set the endpoint URL to: {base}
5. Enter the same API key in the IDE, test the connection, and apply settings.
6. Select a model listed above and send a short chat message.

Model discovery succeeded; generation and feature support depend on the remote
provider/model. Keep your 9Router service and tunnel running.
""")


if __name__ == "__main__":
    main(setup)
