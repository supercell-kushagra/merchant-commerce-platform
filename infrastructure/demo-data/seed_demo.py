#!/usr/bin/env python3
"""
Fills an empty marketplace with a small, realistic demo: four stores, 24 products with photos, three
customers and nine orders in different states (paid, accepted, shipped, delivered, one rejection
that is refunded).

Everything goes through the public HTTP API, exactly as a browser would: stores apply and are
activated by the administrator, customers check out with an Idempotency-Key and pay with the payment
simulator's test card, merchants accept, ship and deliver. Nothing is written to the database
directly, so the data obeys every rule the application enforces, and the order and refund events flow
through the outbox and Kafka like any other.

Run it once, against a marketplace that has none of these stores yet (it refuses otherwise):

    BASE_URL=https://marketplace.example \\
    ADMIN_EMAIL=... ADMIN_PASSWORD=... \\
    DEMO_CUSTOMER_EMAIL=... DEMO_MERCHANT_EMAIL=... \\
    python3 seed_demo.py

DEMO_CUSTOMER_EMAIL and DEMO_MERCHANT_EMAIL become the shared one-click demo accounts once the backend
is started with the same values (see docs/operations/DEPLOYMENT.md). Every account gets a random
password that is never printed: visitors use one-click demo sign-in instead.

Standard library only, so it runs on the server without installing anything.
"""

import http.cookiejar
import json
import os
import secrets
import sys
import time
import urllib.error
import urllib.request
import uuid

TEST_CARD = "4242424242424242"  # payment simulator: captured, webhook after a short delay

STORES = [
    {
        "key": "terracotta",
        "name": "Terracotta Lane",
        "owner": "Meera Nair",
        "email_env": "DEMO_MERCHANT_EMAIL",  # the public demo store
        "products": [
            ("stoneware-mug", "Everyday Stoneware Mug", 54900, 60,
             "Thick-walled 350 ml mug in a soft matte white glaze. Keeps tea hot and is dishwasher safe."),
            ("green-dinner-set", "Forest Green Dinner Set, 8 pieces", 349900, 18,
             "Four dinner plates and four bowls in a deep reactive green glaze. No two pieces are quite alike."),
            ("sand-dinnerware", "Sand Glaze Dinner Set, 6 pieces", 289900, 20,
             "Two dinner plates, two side plates and two bowls in a warm sand glaze with a speckled rim."),
            ("sage-teapot", "Sage Glazed Teapot", 129900, 25,
             "Fluted 800 ml teapot in a pale sage glaze: tea for three, with a lid that stays put while you pour."),
            ("floral-teapot", "Tree of Life Porcelain Teapot", 159900, 15,
             "White porcelain teapot with a hand-finished tree-of-life pattern and gold-banded lid."),
            ("red-cup-saucer", "Brick Red Cup and Saucer", 44900, 48,
             "Wide 220 ml cup with a matching saucer in a glossy brick-red glaze. Made for cappuccino."),
        ],
    },
    {
        "key": "kettle",
        "name": "Kettle & Leaf",
        "owner": "Arjun Rao",
        "email": "kettle-and-leaf@example.com",
        "products": [
            ("masala-chai", "Masala Chai Blend, 250 g", 39000, 80,
             "Strong Assam CTC with cardamom, ginger, cinnamon and clove. Brew it with milk and a little sugar."),
            ("assam-tea", "Assam Breakfast Tea, 250 g", 35000, 70,
             "Malty, full-bodied whole-leaf Assam with a bright amber cup. Takes milk well."),
            ("coffee-beans-dark", "Dark Roast Whole Beans, 250 g", 52000, 65,
             "Chikmagalur arabica and robusta, roasted dark for espresso and South Indian filter coffee. Notes of cocoa."),
            ("coffee-beans-light", "Light Roast Arabica, 250 g", 64000, 40,
             "Single-estate arabica from Coorg, roasted light for pour-over. Bright, with notes of citrus and jaggery."),
            ("coffee-beans-tray", "Roast Sampler, 3 × 100 g", 89000, 30,
             "Light, medium and dark roasts side by side, with brewing notes, to find the one you like best."),
            ("copper-kettle", "Copper Stovetop Kettle, 1.2 L", 249000, 12,
             "Hand-hammered copper kettle with a riveted handle. Polish it now and then with lemon and salt."),
        ],
    },
    {
        "key": "woven",
        "name": "Woven Stories",
        "owner": "Farah Sheikh",
        "email": "woven-stories@example.com",
        "products": [
            ("cushion-blush", "Blush Bobble Cushion Cover", 79900, 40,
             "Cotton cover with a raised bobble texture. 45 × 45 cm with a hidden zip; insert not included."),
            ("cushion-patchwork", "Patchwork Check Cushion Cover", 89900, 35,
             "Woven cotton in squares of rust, mustard and indigo. 45 × 45 cm with a hidden zip."),
            ("cushion-tree", "Tree of Life Cushion Cover", 109900, 30,
             "Printed cotton-linen with a tree-of-life motif in warm reds and greens. 45 × 45 cm."),
            ("cushion-velvet", "Midnight Velvet Cushion Cover", 99900, 30,
             "Soft cotton velvet in deep navy that catches the light. 45 × 45 cm with a hidden zip."),
            ("cushion-plum", "Plum Blossom Cushion Cover", 84900, 35,
             "Bold orange blossoms on a plum ground, printed on heavy cotton. 45 × 45 cm."),
            ("rattan-basket", "Rattan Storage Basket", 145000, 22,
             "Hand-woven rattan, 40 × 30 × 25 cm, for throws, toys or magazines."),
        ],
    },
    {
        "key": "green",
        "name": "Green Corner",
        "owner": "Kabir Malhotra",
        "email": "green-corner@example.com",
        "products": [
            ("pothos-pot", "Golden Pothos in Ceramic Pot", 64900, 45,
             "Easy, fast-growing trailing plant in a 12 cm white ceramic pot. Happy in bright, indirect light."),
            ("calathea-pot", "Striped Calathea in White Pot", 89900, 25,
             "Cream-striped leaves that fold up at night. Likes humidity and indirect light. 10 cm pot."),
            ("jade-pot", "Jade Plant in Terracotta Pot", 39900, 50,
             "Glossy, coin-shaped leaves on a sturdy stem. Water sparingly; loves a sunny windowsill."),
            ("haworthia-pot", "Zebra Haworthia in Yellow Pot", 44900, 40,
             "Small striped succulent in a glazed mustard-yellow pot. Thrives on a little neglect."),
            ("ring-vase", "Ceramic Ring Vase", 119900, 20,
             "Hand-built ring-shaped vase in an unglazed stone finish, 22 cm tall. Beautiful empty or with dried stems."),
            ("pendant-lamp", "Brass Cutwork Pendant Lamp", 329900, 10,
             "Black metal shade with geometric cutwork that throws patterns across the ceiling. E27 holder, 1.5 m cord."),
        ],
    },
]

CUSTOMERS = [
    {"key": "demo", "name": "Demo Customer", "email_env": "DEMO_CUSTOMER_EMAIL"},
    {"key": "ananya", "name": "Ananya Iyer", "email": "ananya.iyer@example.com"},
    {"key": "rohan", "name": "Rohan Mehta", "email": "rohan.mehta@example.com"},
]

# Each order: customer, lines (product image key, quantity), and what each store then does with its
# part. Actions run in order: accept → ship → deliver, or reject.
ORDERS = [
    ("demo", [("stoneware-mug", 2), ("masala-chai", 1)], {"terracotta": "deliver", "kettle": "deliver"}),
    ("demo", [("cushion-velvet", 1), ("cushion-tree", 1), ("pothos-pot", 1)], {"woven": "ship", "green": "accept"}),
    ("demo", [("sage-teapot", 1)], {"terracotta": None}),
    ("ananya", [("coffee-beans-dark", 2), ("copper-kettle", 1)], {"kettle": "deliver"}),
    ("ananya", [("calathea-pot", 1), ("ring-vase", 1), ("rattan-basket", 1)], {"green": "deliver", "woven": "reject"}),
    ("ananya", [("floral-teapot", 1), ("red-cup-saucer", 2)], {"terracotta": None}),
    ("rohan", [("green-dinner-set", 1)], {"terracotta": "accept"}),
    ("rohan", [("assam-tea", 1), ("coffee-beans-light", 1)], {"kettle": "ship"}),
    ("rohan", [("cushion-plum", 2), ("jade-pot", 1)], {"woven": None, "green": None}),
]

STEPS = {"accept": ["accept"], "ship": ["accept", "ship"], "deliver": ["accept", "ship", "deliver"], "reject": ["reject"]}


class Session:
    """One browser: its own cookie jar, and the CSRF token echoed on every state-changing request."""

    def __init__(self, base_url):
        self.base = base_url.rstrip("/")
        self.jar = http.cookiejar.CookieJar()
        self.opener = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(self.jar))
        self.call("GET", "/api/auth/csrf")

    def _csrf(self):
        return next((c.value for c in self.jar if c.name == "XSRF-TOKEN"), "")

    def call(self, method, path, body=None, headers=None, ok=(200, 201, 204)):
        data = None if body is None else json.dumps(body).encode()
        request = urllib.request.Request(self.base + path, data=data, method=method)
        request.add_header("Accept", "application/json")
        if body is not None:
            request.add_header("Content-Type", "application/json")
        if method != "GET":
            request.add_header("X-XSRF-TOKEN", self._csrf())
        for name, value in (headers or {}).items():
            request.add_header(name, value)
        try:
            with self.opener.open(request, timeout=30) as response:
                status, raw = response.status, response.read()
        except urllib.error.HTTPError as error:
            status, raw = error.code, error.read()
        if status not in ok:
            raise SystemExit(f"{method} {path} failed with {status}: {raw[:300].decode(errors='replace')}")
        return json.loads(raw) if raw else None

    def login(self, email, password):
        self.call("POST", "/api/auth/login", {"email": email, "password": password})
        return self


def env(name):
    value = os.environ.get(name, "").strip()
    if not value:
        raise SystemExit(f"Set {name}")
    return value


def main():
    base = env("BASE_URL")
    admin = Session(base).login(env("ADMIN_EMAIL"), env("ADMIN_PASSWORD"))

    existing = {m["name"] for m in admin.call("GET", "/api/admin/merchants")}
    if any(store["name"] in existing for store in STORES):
        raise SystemExit("The demo stores already exist; nothing to do.")

    products = {}  # image key -> (store key, product id, price)
    stores = {}    # store key -> (merchant id, logged-in session)
    for store in STORES:
        email = env(store["email_env"]) if "email_env" in store else store["email"]
        password = secrets.token_urlsafe(24)
        applied = Session(base).call("POST", "/api/merchant-applications", {
            "email": email, "password": password, "displayName": store["owner"], "storeName": store["name"]})
        admin.call("POST", f"/api/admin/merchants/{applied['id']}/activate")
        merchant = Session(base).login(email, password)
        stores[store["key"]] = (applied["id"], merchant)
        for image, name, price, stock, description in store["products"]:
            created = merchant.call("POST", "/api/merchant/products", {
                "name": name, "description": description, "pricePaise": price, "listed": True, "imageKey": image})
            merchant.call("POST", f"/api/merchant/products/{created['id']}/stock-adjustments",
                          {"delta": stock, "reason": "Opening stock"})
            products[image] = (store["key"], created["id"], price)
        print(f"Store ready: {store['name']} ({len(store['products'])} products)")

    customers = {}
    for customer in CUSTOMERS:
        email = env(customer["email_env"]) if "email_env" in customer else customer["email"]
        password = secrets.token_urlsafe(24)
        session = Session(base)
        session.call("POST", "/api/auth/register", {"email": email, "password": password, "displayName": customer["name"]})
        customers[customer["key"]] = session.login(email, password)
    print(f"Customers ready: {len(customers)}")

    for number, (who, lines, outcomes) in enumerate(ORDERS, start=1):
        customer = customers[who]
        order = customer.call("POST", "/api/checkouts", {
            "lines": [{"productId": products[image][1], "quantity": qty, "unitPricePaise": products[image][2]}
                      for image, qty in lines]}, headers={"Idempotency-Key": uuid.uuid4().hex})
        customer.call("POST", f"/api/orders/{order['orderId']}/payment-attempts", {"cardNumber": TEST_CARD},
                      headers={"Idempotency-Key": uuid.uuid4().hex})
        deadline = time.time() + 90
        while True:
            detail = customer.call("GET", f"/api/orders/{order['orderId']}")
            if detail["status"] != "PENDING_PAYMENT":
                break
            if time.time() > deadline:
                raise SystemExit(f"Order {number} was not paid within 90 s")
            time.sleep(1)
        for part in detail["merchantOrders"]:
            store_key = next(k for k, (merchant_id, _) in stores.items() if merchant_id == part["merchantId"])
            for step in STEPS.get(outcomes[store_key]) or []:
                stores[store_key][1].call("POST", f"/api/merchant/orders/{part['id']}/{step}")
        final = customer.call("GET", f"/api/orders/{order['orderId']}")
        print(f"Order {number}: {formatted(final['totalPaise'])}, {final['status']}")

    print("Done. Start the backend with DEMO_CUSTOMER_EMAIL and DEMO_MERCHANT_EMAIL set to enable one-click demo sign-in.")


def formatted(paise):
    return f"₹{paise / 100:,.2f}"


if __name__ == "__main__":
    sys.exit(main())
