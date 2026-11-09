import logging
import os

import uvicorn

from . import config, db, runner
from .web import create_app

logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s: %(message)s")
cfg = config.load()
conn = db.connect(cfg.db_path)
runner.start_scheduler(conn, cfg)
uvicorn.run(create_app(cfg, conn), host=os.environ.get("AVITO_SCOUT_HOST", "127.0.0.1"),
            port=int(os.environ.get("AVITO_SCOUT_PORT", "8793")))
