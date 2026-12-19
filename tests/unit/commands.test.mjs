import { test } from 'node:test';
import assert from 'node:assert/strict';
import { parseLine, LineParser, parseAll, cleanLine, quote, takeQuoted, targetPoint, MAX_WAIT_MS } from '../../js/commands.js';

const els = [
  { id: 1, role: 'textfield', name: 'Search people', x: 12, y: 80, w: 250, h: 42 },
  { id: 2, role: 'button', name: 'Search', x: 270, y: 80, w: 78, h: 42 },
];
const bounds = { width: 360, height: 720 };

test('tap with coordinates and with an element', () => {
  assert.deepEqual(parseLine('tap 10 20').args, { x: 10, y: 20 });
  const c = parseLine('tap #2', { elements: els });
  assert.equal(c.verb, 'tap');
  assert.equal(c.args.element.name, 'Search');
});

test('aliases and lenient syntax models actually write', () => {
  assert.equal(parseLine('click(10, 20)').verb, 'tap');
  assert.deepEqual(parseLine('click(10, 20)').args, { x: 10, y: 20 });
  assert.equal(parseLine('- tap 5 6').verb, 'tap');
  assert.equal(parseLine('1. tap 5 6').verb, 'tap');
  assert.equal(parseLine('`press enter`').args.key, 'enter');
  assert.equal(parseLine('press Return').args.key, 'enter');
  assert.equal(parseLine('highlight 1 2 30 40 "x"').verb, 'box');
  assert.equal(parseLine('swipe 10 600 10 100').verb, 'drag');
  assert.equal(parseLine('ink box 1 2 3 4').verb, 'box');
  assert.equal(parseLine('type “hello”').args.text, 'hello');
  assert.equal(parseLine('```'), null);
});

test('prose is ignored, not an error', () => {
  assert.equal(parseLine('Sure, I will search for Jev now.'), null);
  assert.equal(parseLine('I think the button is blue'), null);
});

test('type keeps escapes and the element', () => {
  const c = parseLine('type #1 "Jev \\"J\\" Patel\\nline2"', { elements: els });
  assert.equal(c.args.text, 'Jev "J" Patel\nline2');
  assert.equal(c.args.element.id, 1);
  assert.equal(parseLine('type "a\\\\b"').args.text, 'a\\b');
});

test('unterminated quotes take the rest of the line', () => {
  assert.equal(parseLine('say "hello there').args.text, 'hello there');
  assert.deepEqual(takeQuoted('"a" rest'), ['a', 'rest']);
});

test('errors: missing element, out of bounds, malformed', () => {
  assert.match(parseLine('tap #9', { elements: els }).error, /not in the table/);
  assert.match(parseLine('tap #1').error, /no element table/);
  assert.match(parseLine('tap 400 10', { bounds }).error, /outside/);
  assert.match(parseLine('tap 10').error, /needs X Y/);
  assert.match(parseLine('press warp').error, /unknown key/);
  assert.match(parseLine('type').error, /needs "text"/);
  assert.match(parseLine('box 1 2 0 4').error, /positive size/);
  assert.match(parseLine('step 0 1 1').error, /1-99/);
});

test('wait is clamped, scroll has a shorthand', () => {
  assert.equal(parseLine('wait 999999').args.ms, MAX_WAIT_MS);
  assert.deepEqual(parseLine('scroll down', { bounds }).args, { x: 180, y: 360, dx: 0, dy: 300 });
  assert.equal(parseLine('scroll up 120', { bounds }).args.dy, -120);
  assert.deepEqual(parseLine('scroll 100 200 0 -50').args, { x: 100, y: 200, dx: 0, dy: -50 });
});

test('drawings parse with labels and elements', () => {
  const s = parseLine('step 2 #2 "search"', { elements: els });
  assert.equal(s.args.k, 2);
  assert.equal(s.args.element.id, 2);
  assert.equal(s.args.label, 'search');
  const b = parseLine('box 10 10 50 20 "here" keep');
  assert.equal(b.args.keep, true);
  assert.equal(parseLine('arrow 1 2 3 4 "a"').args.x2, 3);
  assert.equal(parseLine('circle 5 5 1').args.r, 4);
  assert.equal(parseLine('point #1 "type"', { elements: els }).args.label, 'type');
  assert.match(parseLine('label 1 1').error, /needs "text"/);
  assert.equal(parseLine('answer "## Hi\\n1. one"').args.text, '## Hi\n1. one');
});

test('LineParser runs each line as soon as its newline arrives', () => {
  const p = new LineParser({ elements: els });
  assert.deepEqual(p.feed('tap #'), []);
  const a = p.feed('2\ntype #1 "J');
  assert.equal(a.length, 1);
  assert.equal(a[0].verb, 'tap');
  const b = p.feed('ev"\nOkay done\n');
  assert.equal(b.length, 1);
  assert.equal(b[0].args.text, 'Jev');
  assert.deepEqual(p.prose, ['Okay done']);
  const c = p.feed('done "ok"');
  assert.equal(c.length, 0);
  assert.equal(p.flush()[0].verb, 'done');
  assert.equal(b[0].index, 1);
});

test('parseAll, quote round trip, cleanLine, targetPoint', () => {
  const t = 'He said "hi"\n\\ok\t';
  assert.equal(parseLine(`say ${quote(t)}`).args.text, t);
  assert.equal(parseAll('tap 1 2\nsay "x"\n').length, 2);
  assert.equal(cleanLine('  * tap 1, 2 '), 'tap 1 2');
  assert.deepEqual(targetPoint(parseLine('tap #2', { elements: els })), { x: 309, y: 101 });
  assert.deepEqual(targetPoint(parseLine('box 0 0 10 20')), { x: 5, y: 10 });
  assert.equal(targetPoint(parseLine('say "x"')), null);
});
