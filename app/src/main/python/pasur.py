HTML = ""

SUITS = 'SHDC'
RANKS = 'A23456789TJQK'

def rank(card):
    return card[0]

def number(card):
    r = rank(card)
    if r == 'A':
        return 1
    if r == 'T':
        return 10
    if r in '23456789':
        return int(r)
    return 0

def options(card, board):
    r = rank(card)
    if r == 'J':
        take = [c for c in board if rank(c) not in 'QK']
        return [take] if take else []
    if r in 'QK':
        return [[c] for c in board if rank(c) == r]
    need = 11 - number(card)
    cards = [c for c in board if number(c)]
    results = []

    def find(start, remaining, selected):
        if remaining == 0:
            results.append(selected)
            return
        for i in range(start, len(cards)):
            value = number(cards[i])
            if value <= remaining:
                find(i + 1, remaining - value, selected + [cards[i]])
    find(0, need, [])
    return results

def card_points(cards):
    score = sum((1 for c in cards if rank(c) in 'AJ'))
    if '2C' in cards:
        score += 2
    if 'TD' in cards:
        score += 3
    return score

def clubs(cards):
    return sum((c[1] == 'C' for c in cards))
