import os
import json
import threading

engine = None
started = False


def initialize(directory):

    global engine, started

    if started:
        return "READY"

    os.makedirs(
        directory,
        exist_ok=True
    )

    os.environ["SHAHBARG_HOME"] = directory

    import engine as game_engine

    engine = game_engine

    # Remove incomplete local matches from
    # previous app runs. Keep player profiles.

    with engine.LOCK:

        engine.DB.execute(
            "DELETE FROM rooms"
        )

        engine.DB.commit()

        engine.ROOMS.clear()

    threading.Thread(
        target=engine.tick,
        daemon=True
    ).start()

    started = True

    return "READY"


def request(raw):

    try:

        data = json.loads(raw)

        if not isinstance(data, dict):
            raise ValueError(
                "درخواست نامعتبر"
            )

        if data.get("action") not in {
            "register",
            "profile",
            "edit",
            "ranking",
            "bot",
            "state",
            "play",
            "next",
            "leave",
            "chat"
        }:
            raise ValueError(
                "این قابلیت در نسخه آفلاین فعال نیست"
            )

        with engine.LOCK:

            result = engine.process(data)

            return json.dumps(
                result,
                ensure_ascii=False
            )

    except Exception as error:

        return json.dumps(
            {
                "error": str(error)
            },
            ensure_ascii=False
        )
