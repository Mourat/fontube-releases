import { connect, createServer } from 'node:net'

const NAME = /(youtube|googlevideo|ytimg|ggpht)\.com/

/**
 * A filter as providers have it: it reads the greeting of a connection, and says nothing more when it finds the name of YouTube there.
 * It does not put the pieces of a greeting together again.
 * @param {() => number} port of the server behind it
 */
export const filter = (port) => createServer((client) => {
  client.on('error', () => {})
  let greeting = Buffer.alloc(0)
  client.on('data', function read(data) {
    greeting = Buffer.concat([greeting, data])
    if (greeting.length < 5 || greeting.length < 5 + greeting.readUInt16BE(3)) { return }
    client.off('data', read).pause()

    const isSeen = process.env.OFFLINE_FILTER === 'all' || NAME.test(greeting.subarray(5, 5 + greeting.readUInt16BE(3)).toString('latin1'))
    console.log(isSeen ? 'filter: stopped' : 'filter: passed')
    if (isSeen) { return client.resume() }

    const server = connect(port(), '127.0.0.1', () => { server.write(greeting); client.pipe(server).pipe(client) })
    server.on('error', () => client.destroy())
    client.on('close', () => server.destroy())
  })
})
