import os
import re
import secrets
from typing import Annotated, Literal, TypedDict

from fastapi import FastAPI, Header, HTTPException
from langgraph.graph import END, START, StateGraph
from pydantic import BaseModel, StringConstraints

Topic = Literal["SEARCH", "BOOKING", "PRICE", "MEDICAL_AID", "ACCESSIBILITY"]
Kind = Literal["DIRECTORY", "EMERGENCY", "TOPIC"]


class Question(BaseModel):
    question: Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=300)]


class Classification(BaseModel):
    kind: Kind
    topic: Topic | None = None


class State(TypedDict, total=False):
    question: str
    result: Classification


EMERGENCY = re.compile(
    r"\b(emergency|ambulance|unconscious|not breathing|struggling to breathe|"
    r"chest pain|severe bleeding|suicid\w*|overdose)\b"
)
TOPICS: dict[Topic, re.Pattern] = {
    "SEARCH": re.compile(r"(search|use|open) (the )?directory|find (a )?(provider|clinic|facility|service)"),
    "BOOKING": re.compile(r"book (an )?appointment|request (an )?appointment|open (the )?(patient portal|booking portal)"),
    "PRICE": re.compile(r"(find|compare|view|see) (published )?(prices|fees|service prices)|compare costs"),
    "MEDICAL_AID": re.compile(r"(filter by|search by|find) medical aid|find providers (that )?accept(ing)? medical aid"),
    "ACCESSIBILITY": re.compile(r"(filter by|find|search for) (wheelchair access|accessible providers)|find accessibility information"),
}


def safety(state: State) -> dict:
    if EMERGENCY.search(state["question"]):
        return {"result": Classification(kind="EMERGENCY")}
    return {}


def route(state: State) -> str:
    return END if "result" in state else "topic"


def topic(state: State) -> dict:
    for key, pattern in TOPICS.items():
        if pattern.fullmatch(state["question"]):
            return {"result": Classification(kind="TOPIC", topic=key)}
    return {"result": Classification(kind="DIRECTORY")}


workflow = StateGraph(State)
workflow.add_node("safety", safety)
workflow.add_node("topic", topic)
workflow.add_edge(START, "safety")
workflow.add_conditional_edges("safety", route, [END, "topic"])
workflow.add_edge("topic", END)
graph = workflow.compile()
app = FastAPI(docs_url=None, redoc_url=None, openapi_url=None)


@app.post("/classify")
def classify(body: Question, authorization: Annotated[str | None, Header()] = None) -> Classification:
    token = os.environ.get("NAVIGATION_TOKEN", "")
    supplied = (authorization or "").encode()
    if len(token.encode()) < 32 or not secrets.compare_digest(supplied, ("Bearer " + token).encode()):
        raise HTTPException(status_code=401, detail="Invalid service credentials")
    question = " ".join(body.question.casefold().split()).rstrip("?.")
    question = re.sub(r"^how (do i|can i|to) ", "", question)
    return graph.invoke({"question": question})["result"]
